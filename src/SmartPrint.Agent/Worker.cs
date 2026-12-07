using System.Collections.Concurrent;
using System.IO;
using System.ComponentModel;
using System.Net.Http;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text;
using SmartPrint.Documents;

namespace SmartPrint.Agent;

public sealed class Worker(
    ILogger<Worker> logger,
    IHttpClientFactory httpClientFactory,
    AgentCredentialStore credentialStore,
    WindowsPrinterDiscovery printerDiscovery,
    AgentLocalQueueStore localQueueStore,
    WindowsPrintExecutor printExecutor,
    IsolatedWindowsPrintExecutor isolatedWindowsPrintExecutor,
    LocalAgentApiState localAgentApiState,
    LocalNetworkManager localNetworkManager,
    AgentRuntimeReadiness runtimeReadiness,
    AgentDocumentEncryptionKeyStore documentEncryptionKeyStore,
    IConfiguration configuration) : BackgroundService
{
    private readonly SemaphoreSlim printWorkWakeSignal = new(0, 1);
    private readonly SemaphoreSlim localQueueHandoffWakeSignal = new(0, 1);
    private readonly SemaphoreSlim capabilityEnrichmentGate = new(1, 1);
    private readonly ConcurrentDictionary<Guid, byte> activeOutputJobIds = new();
    private readonly ConcurrentDictionary<string, SemaphoreSlim> printerQueueGates = new(StringComparer.OrdinalIgnoreCase);
    private readonly TimeSpan printWorkPollInterval = TimeSpan.FromSeconds(
        AgentLoopIntervals.ResolvePrintWorkPollIntervalSeconds(
            configuration.GetValue<int?>("Agent:PrintWorkPollIntervalSeconds")));
    private readonly TimeSpan activeSpoolerPollInterval = TimeSpan.FromSeconds(
        AgentLoopIntervals.ResolveActiveSpoolerPollIntervalSeconds(
            configuration.GetValue<int?>("Agent:ActiveSpoolerPollIntervalSeconds")));
    private readonly int maxConcurrentPrinterLanes = AgentLoopIntervals.ResolvePrinterLaneConcurrency(
        configuration.GetValue<int?>("Agent:MaxConcurrentPrinterLanes"));
    private readonly int maxUploadIngestionConcurrency = AgentLoopIntervals.ResolveUploadIngestionConcurrency(
        configuration.GetValue<int?>("Agent:MaxUploadIngestionConcurrency"));

    private int printClaimBatchOffset;
    private readonly TimeSpan pollInterval = TimeSpan.FromSeconds(
        Math.Clamp(configuration.GetValue<int?>("Agent:PollIntervalSeconds") ?? 30, 10, 300));
    private readonly TimeSpan healthSyncInterval = TimeSpan.FromSeconds(
        AgentLoopIntervals.ResolveHealthSyncIntervalSeconds(
            configuration.GetValue<int?>("Agent:HealthSyncIntervalSeconds")));
    private readonly string pdfExportDirectory = ResolvePdfExportDirectory(configuration);
    private readonly object retentionPolicySync = new();
    private TimeSpan completedDocumentRetention = TimeSpan.FromDays(
        Math.Clamp(configuration.GetValue<int?>("Agent:CompletedDocumentRetentionDays") ?? 3, 1, 3650));
    private TimeSpan retentionSweepInterval = TimeSpan.FromHours(
        Math.Clamp(configuration.GetValue<int?>("Agent:RetentionSweepHours") ?? 1, 1, 24));
    private bool hasReceivedPlatformRetentionPolicy;

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        logger.LogInformation("QRtoPrint Smart Print Agent started.");

        // Keep cloud presence independent from document storage, printer enumeration,
        // queue handoff and potentially slow Windows spooler operations. Each loop has
        // its own retry boundary so one local failure cannot silently stop heartbeats.
        await Task.WhenAll(
            RunHeartbeatLoopAsync(stoppingToken),
            RunPrinterInventoryLoopAsync(stoppingToken),
            RunPrintWorkLoopAsync(stoppingToken),
            RunLocalQueueHandoffLoopAsync(stoppingToken),
            RunAuthorizedPrintDispatchLoopAsync(stoppingToken),
            RunPrivateRelayLoopAsync(stoppingToken),
            RunPrivateDocumentPurgeLoopAsync(stoppingToken),
            RunPrivateSpoolerCleanupLoopAsync(stoppingToken),
            RunDiagnosticReconciliationLoopAsync(stoppingToken));
    }

    // A PostgreSQL-backed long poll wakes this Agent as soon as its own shop
    // receives a private relay. The bounded server wait is the recovery path if a
    // notification listener is restarting; idle shops no longer poll every 4 seconds.
    private async Task RunPrivateRelayLoopAsync(CancellationToken cancellationToken)
    {
        var consecutiveFailures = 0;
        while (!cancellationToken.IsCancellationRequested)
        {
            var pollSucceeded = false;
            try
            {
                var credentials = LoadSecureCredentials();
                if (credentials is not null)
                {
                    using var client = httpClientFactory.CreateClient("cloud");
                    client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
                    pollSucceeded = await ProcessPrivateCloudRelaysAsync(client, credentials, cancellationToken);
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Private encrypted relay check failed; the Agent will retry automatically.");
            }

            if (pollSucceeded)
            {
                // The per-Agent PostgreSQL signal is shared by private uploads,
                // paid-document assignment and authorised print dispatch.
                SignalPrintWork();
                consecutiveFailures = 0;
                continue;
            }

            consecutiveFailures = Math.Min(consecutiveFailures + 1, 16);
            var retryDelayMilliseconds = AgentLoopIntervals.ResolvePrivateRelayRetryDelayMilliseconds(
                consecutiveFailures, Random.Shared.NextDouble());
            try { await Task.Delay(TimeSpan.FromMilliseconds(retryDelayMilliseconds), cancellationToken); }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { break; }
        }
    }

    private async Task<bool> ProcessPrivateCloudRelaysAsync(
        HttpClient client, AgentCredentials credentials, CancellationToken cancellationToken)
    {
        using var pendingResponse = await SendAgentGetRequestAsync(
            client, credentials, $"api/v1/agent/private-relays/pending?waitSeconds={AgentCloudHttpTiming.PrivateRelayPendingWaitSeconds}", cancellationToken);
        if (!pendingResponse.IsSuccessStatusCode)
        {
            if (pendingResponse.StatusCode != HttpStatusCode.NotFound)
                logger.LogWarning("Private relay long-poll returned HTTP {StatusCode}.", (int)pendingResponse.StatusCode);
            return false;
        }

        var pending = await pendingResponse.Content.ReadFromJsonAsync<AgentPrivateRelayPendingResponse>(cancellationToken);
        if (pending?.Items is null || pending.Items.Count == 0) return true;

        var retryableFlags = await RunBoundedAsync(
            pending.Items,
            maxUploadIngestionConcurrency,
            ticket => ProcessSinglePrivateCloudRelayAsync(client, credentials, ticket, cancellationToken),
            cancellationToken);
        return !retryableFlags.Any(flag => flag);
    }

    private async Task<bool> ProcessSinglePrivateCloudRelayAsync(
        HttpClient client,
        AgentCredentials credentials,
        AgentPrivateRelayItem ticket,
        CancellationToken cancellationToken)
    {
        var retryableFailure = false;
        {
            cancellationToken.ThrowIfCancellationRequested();
            byte[]? ciphertext = null;
            byte[]? aesKey = null;
            byte[]? iv = null;
            byte[]? aad = null;
            byte[]? plaintext = null;
            try
            {
                // If an earlier attempt already decrypted and DPAPI-protected this exact
                // document, do not download or decrypt it again. Revalidate the protected
                // local copy and retry only the server acknowledgement.
                var stagedEntry = localQueueStore.Find(ticket.PrintJobId);
                if (stagedEntry is not null && stagedEntry.PrivatePrinting &&
                    stagedEntry.State == "LOCAL_UPLOAD_STAGED")
                {
                    if (stagedEntry.SizeBytes != ticket.SizeBytes ||
                        !string.Equals(stagedEntry.Sha256, ticket.Sha256, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidDataException("The protected local copy does not match the pending private relay.");

                    DocumentAnalysis stagedAnalysis;
                    using (var stagedDocument = localQueueStore.OpenDocumentReadStream(
                        ticket.PrintJobId, credentials.AgentDeviceId))
                    {
                        stagedAnalysis = DocumentAnalyzer.Analyse(
                            stagedDocument, ticket.FileExtension, ticket.PrintKind == "PHOTO");
                    }
                    if (!string.Equals(stagedAnalysis.Extension, ticket.FileExtension, StringComparison.OrdinalIgnoreCase) ||
                        !string.Equals(stagedAnalysis.MediaType, ticket.MediaType, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidDataException("The protected local copy no longer matches the original file type.");

                    using var stagedCompletion = await SendAgentRequestAsync(
                        client, credentials,
                        $"api/v1/agent/private-relays/{ticket.TicketId:D}/complete",
                        new LocalPrintUploadCompletionRequest(
                            stagedAnalysis.PageCount, stagedAnalysis.PageSizesJson, stagedAnalysis.Extension,
                            stagedAnalysis.MediaType, ticket.SizeBytes, ticket.Sha256),
                        cancellationToken);
                    if (!stagedCompletion.IsSuccessStatusCode)
                    {
                        if (!await RejectPermanentPrivateRelayCompletionAsync(
                                client, credentials, ticket, stagedCompletion, cancellationToken))
                        {
                            logger.LogWarning("Private relay completion for {JobNumber} returned HTTP {StatusCode}; its existing protected local copy is retained for acknowledgement retry.", ticket.JobNumber, (int)stagedCompletion.StatusCode);
                            retryableFailure = true;
                        }
                    }
                    else
                    {
                        await localQueueStore.MarkLocalUploadFinalizedAsync(ticket.PrintJobId, cancellationToken);
                        logger.LogInformation("Private relay {JobNumber} was confirmed using its existing protected local copy; no second payload download was needed.", ticket.JobNumber);
                    }
                    return retryableFailure;
                }

                await ReportPrivateRelayStageAsync(
                    client, credentials, ticket.TicketId, "DOWNLOADING_ENCRYPTED_PAYLOAD", cancellationToken);
                using var transferTimeout = AgentCloudHttpTiming.CreateDocumentTransferCancellationSource(cancellationToken);
                using var contentResponse = await SendAgentGetRequestAsync(
                    client, credentials,
                    $"api/v1/agent/private-relays/{ticket.TicketId:D}/content",
                    transferTimeout.Token,
                    AgentCloudHttpTiming.DocumentResponseCompletionOption);
                if (!contentResponse.IsSuccessStatusCode)
                {
                    if (contentResponse.StatusCode == HttpStatusCode.NotFound)
                    {
                        // After disaster recovery the relay ciphertext is intentionally
                        // absent. If no DPAPI-protected local queue copy was found above,
                        // fail this ticket explicitly so the customer can re-upload.
                        using var excluded = await SendAgentRequestAsync(
                            client, credentials,
                            $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
                            new AgentPrivateRelayRejectRequest(
                                "restore_content_excluded",
                                "The private relay payload was intentionally excluded from disaster recovery and no protected local queue copy was available. Please upload the original file again."),
                            cancellationToken);
                        if (!excluded.IsSuccessStatusCode)
                            retryableFailure = true;
                        else
                            logger.LogWarning("Private relay {JobNumber} was marked for re-upload because neither its relay payload nor a protected local queue copy was available after restore.", ticket.JobNumber);
                    }
                    else
                    {
                        logger.LogWarning("Encrypted relay payload for {JobNumber} returned HTTP {StatusCode}.", ticket.JobNumber, (int)contentResponse.StatusCode);
                        retryableFailure = true;
                    }
                    return retryableFailure;
                }

                var wrappedKey = contentResponse.Headers.TryGetValues("X-Print-Encrypted-Key", out var keyValues)
                    ? keyValues.FirstOrDefault() : null;
                var encryptedFormat = contentResponse.Headers.TryGetValues("X-Print-Encrypted-Format", out var formatValues)
                    ? formatValues.FirstOrDefault() : null;
                if (string.IsNullOrWhiteSpace(wrappedKey))
                    throw new InvalidDataException("The encrypted relay key envelope is incomplete.");

                if (string.Equals(encryptedFormat, "QSP2", StringComparison.Ordinal))
                {
                    byte[]? qsp2Key = null;
                    string? stagingPath = null;
                    try
                    {
                        await ReportPrivateRelayStageAsync(
                            client, credentials, ticket.TicketId, "DECRYPTING_AND_AUTHENTICATING", cancellationToken);
                        qsp2Key = documentEncryptionKeyStore.DecryptWrappedAesKey(wrappedKey);
                        stagingPath = await localQueueStore.CreatePrivateUploadStagingPathAsync(cancellationToken);
                        await using (var encryptedStream = await contentResponse.Content.ReadAsStreamAsync(transferTimeout.Token))
                        await using (var decryptedOutput = new FileStream(
                            stagingPath, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                            64 * 1024, FileOptions.Asynchronous | FileOptions.WriteThrough))
                        {
                            var metadata = await Qsp2DocumentFormat.DecryptAsync(
                                encryptedStream,
                                decryptedOutput,
                                qsp2Key,
                                credentials.AgentDeviceId,
                                ticket.PrintJobId,
                                UploadLimits.MaxFileBytes,
                                transferTimeout.Token);
                            if (metadata.PlaintextLength != ticket.SizeBytes ||
                                !string.Equals(metadata.Sha256, ticket.Sha256, StringComparison.OrdinalIgnoreCase))
                                throw new InvalidDataException("The QSP2 private document failed its authorised size or SHA-256 check.");
                            await decryptedOutput.FlushAsync(transferTimeout.Token);
                        }

                        await using var qsp2Plaintext = new FileStream(
                            stagingPath, FileMode.Open, FileAccess.Read, FileShare.Read,
                            64 * 1024, FileOptions.RandomAccess);
                        await ReportPrivateRelayStageAsync(
                            client, credentials, ticket.TicketId, "VALIDATING_DOCUMENT", cancellationToken);
                        DocumentAnalysis qsp2Analysis;
                        try
                        {
                            qsp2Analysis = DocumentAnalyzer.Analyse(qsp2Plaintext, ticket.FileExtension, ticket.PrintKind == "PHOTO");
                        }
                        catch (DocumentValidationException exception)
                        {
                            using var rejectedDocument = await SendAgentRequestAsync(
                                client, credentials,
                                $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
                                new AgentPrivateRelayRejectRequest("document_not_supported", exception.Message),
                                cancellationToken);
                            if (!rejectedDocument.IsSuccessStatusCode) retryableFailure = true;
                            return retryableFailure;
                        }
                        if (!string.Equals(qsp2Analysis.Extension, ticket.FileExtension, StringComparison.OrdinalIgnoreCase) ||
                            !string.Equals(qsp2Analysis.MediaType, ticket.MediaType, StringComparison.OrdinalIgnoreCase))
                            throw new InvalidDataException("The QSP2 document content does not match its authorised file type.");

                        var qsp2Job = new AgentClaimedJob(
                            ticket.PrintJobId, ticket.JobNumber, "AWAITING_CONFIGURATION",
                            qsp2Analysis.PageCount, ticket.Copies, ticket.ColourMode, ticket.PaperSize,
                            ticket.IsDuplex, "INR", 0, ticket.PrinterDeviceId, ticket.PrinterName,
                            ticket.QueueName, "Private document", qsp2Analysis.MediaType, ticket.SizeBytes,
                            ticket.Sha256, ticket.ExpiresUtc, "LOCAL_AGENT",
                            ticket.OutputMode, ticket.Orientation,
                            PdfBrandingEnabled: false, PrivatePrinting: true, PrintKind: ticket.PrintKind,
                            PagesPerSheet: ticket.PagesPerSheet,
                    PhotoPaperFinish: ticket.PhotoPaperFinish,
                    PhotoOutputLayout: ticket.PhotoOutputLayout,
                    PhotoSizeCode: ticket.PhotoSizeCode);

                        qsp2Plaintext.Position = 0;
                        await ReportPrivateRelayStageAsync(
                            client, credentials, ticket.TicketId, "SECURING_LOCAL_QUEUE", cancellationToken);
                        await localQueueStore.EnqueueLocalUploadStreamingAsync(
                            qsp2Job, credentials.AgentDeviceId, qsp2Plaintext, transferTimeout.Token);
                        using var qsp2Completion = await SendAgentRequestAsync(
                            client, credentials,
                            $"api/v1/agent/private-relays/{ticket.TicketId:D}/complete",
                            new LocalPrintUploadCompletionRequest(
                                qsp2Analysis.PageCount, qsp2Analysis.PageSizesJson, qsp2Analysis.Extension,
                                qsp2Analysis.MediaType, ticket.SizeBytes, ticket.Sha256),
                            cancellationToken);
                        if (!qsp2Completion.IsSuccessStatusCode)
                        {
                            if (!await RejectPermanentPrivateRelayCompletionAsync(
                                    client, credentials, ticket, qsp2Completion, cancellationToken))
                            {
                                logger.LogWarning("QSP2 private relay completion for {JobNumber} returned HTTP {StatusCode}; the protected local copy is retained for retry.", ticket.JobNumber, (int)qsp2Completion.StatusCode);
                                retryableFailure = true;
                            }
                            return retryableFailure;
                        }

                        await localQueueStore.MarkLocalUploadFinalizedAsync(ticket.PrintJobId, cancellationToken);
                        logger.LogInformation("QSP2 private relay {JobNumber} was authenticated and secured in the shop's protected local queue.", ticket.JobNumber);
                    }
                    finally
                    {
                        if (stagingPath is not null)
                            await localQueueStore.ErasePrivateUploadStagingFileAsync(stagingPath);
                        if (qsp2Key is not null) CryptographicOperations.ZeroMemory(qsp2Key);
                    }
                    return retryableFailure;
                }

                var ivText = contentResponse.Headers.TryGetValues("X-Print-Encrypted-Iv", out var ivValues)
                    ? ivValues.FirstOrDefault() : null;
                if (string.IsNullOrWhiteSpace(ivText))
                    throw new InvalidDataException("The legacy encrypted relay envelope is incomplete.");

                ciphertext = await contentResponse.Content.ReadAsByteArrayAsync(transferTimeout.Token);
                if (ticket.SizeBytes is <= 0 or > UploadLimits.MaxFileBytes ||
                    ciphertext.LongLength != ticket.SizeBytes + UploadLimits.PrivateRelayEncryptionOverheadBytes)
                    throw new InvalidDataException("The encrypted relay payload size does not match its ticket.");

                aesKey = documentEncryptionKeyStore.DecryptWrappedAesKey(wrappedKey);
                iv = Convert.FromBase64String(ivText);
                if (aesKey.Length != 32 || iv.Length != 12)
                    throw new CryptographicException("The private relay key envelope has an unsupported size.");

                plaintext = new byte[checked((int)ticket.SizeBytes)];
                aad = Encoding.UTF8.GetBytes(
                    $"SmartPrint.PrivatePrinting.v1|{ticket.TicketId}|{ticket.PrintJobId}|{ticket.SizeBytes}|{ticket.Sha256}");
                using (var aes = new AesGcm(aesKey, 16))
                    aes.Decrypt(iv, ciphertext.AsSpan(0, checked((int)ticket.SizeBytes)),
                        ciphertext.AsSpan(checked((int)ticket.SizeBytes), 16), plaintext, aad);

                var actualHash = Convert.ToHexString(SHA256.HashData(plaintext)).ToLowerInvariant();
                if (!string.Equals(actualHash, ticket.Sha256, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException("The decrypted private document failed its SHA-256 check.");

                DocumentAnalysis analysis;
                try { analysis = DocumentAnalyzer.Analyse(plaintext, ticket.FileExtension, ticket.PrintKind == "PHOTO"); }
                catch (DocumentValidationException exception)
                {
                    using var rejected = await SendAgentRequestAsync(
                        client, credentials,
                        $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
                        new AgentPrivateRelayRejectRequest(
                            "document_not_supported",
                            exception.Message),
                        cancellationToken);
                    if (!rejected.IsSuccessStatusCode)
                    {
                        logger.LogWarning("Invalid private relay {JobNumber} could not be reported to the API (HTTP {StatusCode}); it will be retried.", ticket.JobNumber, (int)rejected.StatusCode);
                        retryableFailure = true;
                    }
                    else
                    {
                        logger.LogInformation("Private relay {JobNumber} was rejected before entering the payable print queue: {Reason}.", ticket.JobNumber, exception.Message);
                    }
                    return retryableFailure;
                }

                if (!string.Equals(analysis.Extension, ticket.FileExtension, StringComparison.OrdinalIgnoreCase) ||
                    !string.Equals(analysis.MediaType, ticket.MediaType, StringComparison.OrdinalIgnoreCase))
                {
                    const string message = "The document content does not match the detected upload format. Select the original file again.";
                    using var rejected = await SendAgentRequestAsync(
                        client, credentials,
                        $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
                        new AgentPrivateRelayRejectRequest("document_content_type_mismatch", message),
                        cancellationToken);
                    if (!rejected.IsSuccessStatusCode)
                    {
                        logger.LogWarning("Private relay {JobNumber} format mismatch could not be recorded (HTTP {StatusCode}); it will be retried.", ticket.JobNumber, (int)rejected.StatusCode);
                        retryableFailure = true;
                    }
                    return retryableFailure;
                }

                var job = new AgentClaimedJob(
                    ticket.PrintJobId, ticket.JobNumber, "AWAITING_CONFIGURATION",
                    analysis.PageCount, ticket.Copies, ticket.ColourMode, ticket.PaperSize,
                    ticket.IsDuplex, "INR", 0, ticket.PrinterDeviceId, ticket.PrinterName,
                    ticket.QueueName, "Private document", analysis.MediaType, ticket.SizeBytes,
                    ticket.Sha256, ticket.ExpiresUtc, "LOCAL_AGENT",
                    ticket.OutputMode, ticket.Orientation,
                    PdfBrandingEnabled: false, PrivatePrinting: true, PrintKind: ticket.PrintKind,
                    PagesPerSheet: ticket.PagesPerSheet,
                    PhotoPaperFinish: ticket.PhotoPaperFinish,
                    PhotoOutputLayout: ticket.PhotoOutputLayout,
                    PhotoSizeCode: ticket.PhotoSizeCode);

                // Re-encrypt the authenticated private plaintext into the new
                // DPAPI-key-wrapped QSP2 queue format before acknowledging the relay.
                // The v1 relay itself remains whole-file until the browser/relay protocol
                // is upgraded together; local queue persistence is now bounded-memory.
                await using (var plaintextStream = new MemoryStream(plaintext, writable: false))
                {
                    await localQueueStore.EnqueueLocalUploadStreamingAsync(
                        job, credentials.AgentDeviceId, plaintextStream, transferTimeout.Token);
                }
                using var completion = await SendAgentRequestAsync(
                    client, credentials,
                    $"api/v1/agent/private-relays/{ticket.TicketId:D}/complete",
                    new LocalPrintUploadCompletionRequest(
                        analysis.PageCount, analysis.PageSizesJson, analysis.Extension,
                        analysis.MediaType, ticket.SizeBytes, ticket.Sha256),
                    cancellationToken);
                if (!completion.IsSuccessStatusCode)
                {
                    if (!await RejectPermanentPrivateRelayCompletionAsync(
                            client, credentials, ticket, completion, cancellationToken))
                    {
                        logger.LogWarning("Private relay completion for {JobNumber} returned HTTP {StatusCode}; the protected local copy is retained for retry.", ticket.JobNumber, (int)completion.StatusCode);
                        retryableFailure = true;
                    }
                    return retryableFailure;
                }

                await localQueueStore.MarkLocalUploadFinalizedAsync(ticket.PrintJobId, cancellationToken);
                logger.LogInformation("Private relay {JobNumber} was decrypted and secured in the shop's protected local queue.", ticket.JobNumber);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (CryptographicException exception)
            {
                using var rejected = await SendAgentRequestAsync(
                    client, credentials,
                    $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
                    new AgentPrivateRelayRejectRequest(
                        "private_document_decryption_failed",
                        "The shop computer could not securely open this file. Please select the document again."),
                    cancellationToken);
                if (!rejected.IsSuccessStatusCode) retryableFailure = true;
                logger.LogWarning(exception, "Private relay {JobNumber} failed authenticated decryption; the file was rejected before payment.", ticket.JobNumber);
            }
            catch (InvalidDataException exception)
            {
                using var rejected = await SendAgentRequestAsync(
                    client, credentials,
                    $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
                    new AgentPrivateRelayRejectRequest(
                        "private_document_integrity_failed",
                        "The file did not pass its security and integrity checks. Please select it again."),
                    cancellationToken);
                if (!rejected.IsSuccessStatusCode) retryableFailure = true;
                logger.LogWarning(exception, "Private relay {JobNumber} failed its integrity checks; the file was rejected before payment.", ticket.JobNumber);
            }
            catch (Exception exception)
            {
                retryableFailure = true;
                logger.LogError(exception, "Private relay {JobNumber} could not be staged. Its encrypted cloud copy remains available for a safe retry.", ticket.JobNumber);
            }
            finally
            {
                if (ciphertext is not null) CryptographicOperations.ZeroMemory(ciphertext);
                if (aesKey is not null) CryptographicOperations.ZeroMemory(aesKey);
                if (iv is not null) CryptographicOperations.ZeroMemory(iv);
                if (aad is not null) CryptographicOperations.ZeroMemory(aad);
                if (plaintext is not null) CryptographicOperations.ZeroMemory(plaintext);
            }
        }

        return retryableFailure;
    }

    private static async Task<TResult[]> RunBoundedAsync<TItem, TResult>(
        IReadOnlyList<TItem> items,
        int maxConcurrency,
        Func<TItem, Task<TResult>> worker,
        CancellationToken cancellationToken)
    {
        if (items.Count == 0) return Array.Empty<TResult>();
        using var gate = new SemaphoreSlim(maxConcurrency, maxConcurrency);
        var tasks = items.Select(async item =>
        {
            await gate.WaitAsync(cancellationToken);
            try { return await worker(item); }
            finally { gate.Release(); }
        }).ToArray();
        return await Task.WhenAll(tasks);
    }

    private async Task RunHeartbeatLoopAsync(CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                await SendHeartbeatAsync(cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "Smart Print API is unavailable. The Agent will retry its heartbeat.");
            }
            catch (TaskCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                logger.LogWarning("Smart Print heartbeat timed out. The Agent will retry.");
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Unexpected Agent heartbeat error.");
            }

            try
            {
                await Task.Delay(healthSyncInterval, cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private async Task SendHeartbeatAsync(CancellationToken cancellationToken)
    {
        AgentCredentials? credentials;
        try
        {
            credentials = LoadSecureCredentials();
        }
        catch (Exception exception) when (
            exception is CryptographicException or IOException or JsonException or UnauthorizedAccessException or InvalidOperationException)
        {
            runtimeReadiness.MarkHeartbeatFailure("identity_unavailable");
            logger.LogError(exception, "The saved Agent identity could not be read. Cloud presence is paused until the owner repairs the local pairing.");
            return;
        }

        if (credentials is null)
        {
            runtimeReadiness.MarkHeartbeatFailure("not_paired");
            logger.LogWarning("This computer is not paired. Connect it from the SmartPrint desktop app.");
            return;
        }

        string? documentEncryptionPublicKey = null;
        try
        {
            documentEncryptionPublicKey = documentEncryptionKeyStore.GetOrCreatePublicKey();
        }
        catch (Exception exception) when (exception is CryptographicException or IOException or UnauthorizedAccessException or InvalidOperationException)
        {
            logger.LogError(exception, "The Agent document-encryption key is unavailable. Private Printing will remain disabled until the local key can be opened.");
        }

        using var client = httpClientFactory.CreateClient("cloud");
        client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
        AgentQueueStorageSnapshot? storageSnapshot = null;
        try
        {
            storageSnapshot = localQueueStore.GetStorageSnapshot(pdfExportDirectory);
        }
        catch (Exception exception) when (
            exception is IOException or UnauthorizedAccessException or InvalidOperationException or OverflowException)
        {
            logger.LogWarning(exception, "Could not measure local Agent storage; the heartbeat will continue without a storage snapshot.");
        }

        using var heartbeat = await SendAgentRequestAsync(
            client,
            credentials,
            "api/v1/agent/heartbeat",
            new
            {
                version = typeof(Worker).Assembly.GetName().Version?.ToString() ?? "1.0.0",
                operatingSystem = Environment.OSVersion.VersionString,
                localEndpoints = GetLocalEndpointsForHeartbeat(),
                documentEncryptionPublicKey,
                storageSnapshot
            },
            cancellationToken);

        if (heartbeat.StatusCode == HttpStatusCode.Unauthorized)
        {
            runtimeReadiness.MarkHeartbeatFailure("heartbeat_unauthorized");
            // An invalid/revoked device secret cannot be reused. Remove only the
            // identity that sent this heartbeat; a newer concurrent pairing survives.
            if (credentialStore.DeleteIfMatches(credentials))
            {
                logger.LogError("The shop no longer accepts this Agent identity. Local credentials were cleared; connect this computer again after the shop owner authorises it.");
            }
            else
            {
                logger.LogInformation("A stale heartbeat was rejected after the local Agent identity changed. The newer pairing was preserved.");
            }
            return;
        }

        if (heartbeat.StatusCode == HttpStatusCode.Forbidden)
        {
            runtimeReadiness.MarkHeartbeatFailure("heartbeat_forbidden");
            // A forbidden response may mean the shop is suspended. Retain the
            // identity to avoid accidentally moving this computer to another shop.
            logger.LogWarning("The current shop does not permit this Agent to sync. The saved device identity was retained.");
            return;
        }

        if (!heartbeat.IsSuccessStatusCode)
        {
            runtimeReadiness.MarkHeartbeatFailure($"heartbeat_http_{(int)heartbeat.StatusCode}");
            logger.LogWarning("Agent heartbeat failed with HTTP {StatusCode}.", (int)heartbeat.StatusCode);
            return;
        }

        runtimeReadiness.MarkHeartbeatSuccess();
        var serverConfiguration = await heartbeat.Content.ReadFromJsonAsync<AgentHeartbeatResponse>(
            cancellationToken: cancellationToken);
        if (serverConfiguration is null)
        {
            logger.LogWarning("The Agent heartbeat response was empty; the previous runtime configuration is retained.");
            return;
        }

        if (serverConfiguration.AgentCompletedDocumentRetentionDays is int retentionDays &&
            serverConfiguration.AgentRetentionSweepHours is int sweepHours)
        {
            lock (retentionPolicySync)
            {
                completedDocumentRetention = TimeSpan.FromDays(Math.Clamp(retentionDays, 1, 3650));
                retentionSweepInterval = TimeSpan.FromHours(Math.Clamp(sweepHours, 1, 24));
                hasReceivedPlatformRetentionPolicy = true;
            }
        }

        if (Uri.TryCreate(serverConfiguration.PublicBaseUrl, UriKind.Absolute, out var configuredBaseUri) &&
            configuredBaseUri.Scheme == Uri.UriSchemeHttps &&
            configuredBaseUri.AbsolutePath == "/" &&
            string.IsNullOrEmpty(configuredBaseUri.Query) &&
            string.IsNullOrEmpty(configuredBaseUri.Fragment) &&
            string.IsNullOrEmpty(configuredBaseUri.UserInfo))
        {
            var currentBaseUrl = configuredBaseUri.GetLeftPart(UriPartial.Authority);
            if (!string.Equals(credentials.ApiBaseUrl.TrimEnd('/'), currentBaseUrl, StringComparison.OrdinalIgnoreCase))
            {
                credentials = credentials with { ApiBaseUrl = currentBaseUrl };
                credentialStore.Save(credentials);
                logger.LogInformation("Updated the Agent API destination from the canonical HTTPS public URL.");
            }
        }

        var trustedOrigins = serverConfiguration.AllowedPortalOrigins;
        if (trustedOrigins is { Count: > 0 })
        {
            localAgentApiState.SetTrustedPortalOrigins(trustedOrigins);
        }
        else
        {
            localAgentApiState.SetTrustedPortalOrigins([serverConfiguration.PublicBaseUrl ?? string.Empty]);
        }
    }

    private AgentCredentials? LoadSecureCredentials() =>
        credentialStore.LoadForCloudRequests(configuration["Agent:ApiBaseUrl"]);

    private IReadOnlyList<string> GetLocalEndpointsForHeartbeat()
    {
        if (!localAgentApiState.IsRunning) return Array.Empty<string>();
        try
        {
            return localNetworkManager.GetSnapshot().Endpoints;
        }
        catch (Exception exception) when (
            exception is NetworkInformationException or InvalidOperationException or IOException or UnauthorizedAccessException or System.Security.SecurityException)
        {
            logger.LogWarning("The selected shop network could not be read ({FailureType}); the Agent heartbeat will continue without a local endpoint.", exception.GetType().Name);
            return Array.Empty<string>();
        }
    }

    private async Task RunPrinterInventoryLoopAsync(CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                await SyncPrinterInventoryAsync(cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "The Agent could not synchronize printer inventory; the previous server inventory is retained.");
            }
            catch (TaskCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                logger.LogWarning("Printer inventory synchronization timed out; the previous server inventory is retained.");
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Unexpected printer inventory synchronization error.");
            }

            try
            {
                await Task.Delay(healthSyncInterval, cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private async Task SyncPrinterInventoryAsync(CancellationToken cancellationToken)
    {
        AgentCredentials? credentials;
        try
        {
            credentials = LoadSecureCredentials();
        }
        catch (Exception exception) when (
            exception is CryptographicException or IOException or JsonException or UnauthorizedAccessException or InvalidOperationException)
        {
            runtimeReadiness.MarkPrinterInventoryFailure("printer_identity_unavailable");
            logger.LogError(exception, "The saved Agent identity could not be read. Printer synchronization is paused.");
            return;
        }

        if (credentials is null)
        {
            runtimeReadiness.MarkPrinterInventoryFailure("printer_agent_unpaired");
            return;
        }

        // Publish queue names/status first. Vendor capability probes must not hide
        // newly installed printers or make a healthy queue wait behind a bad driver.
        var metadata = await printerDiscovery.TryDiscoverMetadataAsync(cancellationToken);
        if (!metadata.Success)
        {
            runtimeReadiness.MarkPrinterInventoryFailure("printer_discovery_failed");
            logger.LogWarning("Skipping this printer inventory sync because Windows queue discovery failed; the server's last known queues are retained.");
            return;
        }

        using (var client = httpClientFactory.CreateClient("cloud"))
        {
            client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
            if (!await SyncPrinterInventoryBatchAsync(client, credentials, metadata.Printers, cancellationToken))
            {
                runtimeReadiness.MarkPrinterInventoryFailure("printer_sync_failed");
                return;
            }
        }

        // Queue availability is fresh now, even while capability enrichment continues.
        runtimeReadiness.MarkPrinterInventorySuccess(metadata.Printers.Count);
        if (!await capabilityEnrichmentGate.WaitAsync(0, cancellationToken))
            return;

        // The inventory loop remains free to refresh queue health on its normal
        // cadence. At most one capability-enrichment batch runs at a time.
        _ = EnrichAndSyncPrinterCapabilitiesAsync(credentials, metadata.Printers, cancellationToken);
    }

    private async Task EnrichAndSyncPrinterCapabilitiesAsync(
        AgentCredentials credentials,
        IReadOnlyList<DiscoveredPrinter> metadata,
        CancellationToken cancellationToken)
    {
        try
        {
            var enriched = await printerDiscovery.EnrichCapabilitiesAsync(metadata, cancellationToken);
            if (!enriched.Success)
                return;

            // Capability probes may take longer than an inventory heartbeat. Re-read
            // the current Windows queues before syncing so old Ready/Offline/port data
            // from the original probe snapshot cannot overwrite a newer queue state.
            var currentMetadata = await printerDiscovery.TryDiscoverMetadataAsync(cancellationToken);
            if (!currentMetadata.Success)
            {
                logger.LogWarning("Could not refresh Windows queue metadata after capability probing; keeping the last published live queue state.");
                return;
            }

            var currentWithCapabilities = WindowsPrinterDiscovery.ApplyCapabilitySnapshots(
                currentMetadata.Printers, enriched.Printers);

            using var client = httpClientFactory.CreateClient("cloud");
            client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
            if (!await SyncPrinterInventoryBatchAsync(client, credentials, currentWithCapabilities, cancellationToken))
                logger.LogWarning("Printer capability enrichment could not be synchronized; published queue status remains available.");
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            // Normal service shutdown.
        }
        catch (Exception exception)
        {
            logger.LogWarning(exception, "Printer capability enrichment failed; discovered Windows queues remain available.");
        }
        finally
        {
            capabilityEnrichmentGate.Release();
        }
    }

    private async Task<bool> SyncPrinterInventoryBatchAsync(
        HttpClient client,
        AgentCredentials credentials,
        IReadOnlyList<DiscoveredPrinter> printers,
        CancellationToken cancellationToken)
    {
        using var sync = await SendAgentRequestAsync(
            client,
            credentials,
            "api/v1/agent/printers/sync",
            new { printers },
            cancellationToken);

        if (sync.IsSuccessStatusCode)
        {
            logger.LogInformation("Synchronized {PrinterCount} Windows printer queues with the shop.", printers.Count);
            return true;
        }

        logger.LogWarning("Printer inventory synchronization failed with HTTP {StatusCode}; the last successful inventory is retained.", (int)sync.StatusCode);
        return false;
    }

    private async Task RunPrintWorkLoopAsync(CancellationToken cancellationToken)
    {
        var retryDelay = TimeSpan.FromSeconds(5);
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                await localQueueStore.InitializeAsync(cancellationToken);
                runtimeReadiness.SetQueueInitialized(true);
                break;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception exception)
            {
                runtimeReadiness.SetQueueInitialized(false, "queue_initialization_failed");
                logger.LogCritical(exception, "The protected local queue could not be initialized. Print handoff is paused and will retry automatically.");
                await Task.Delay(retryDelay, cancellationToken);
                retryDelay = TimeSpan.FromSeconds(Math.Min(retryDelay.TotalSeconds * 2, 60));
            }
        }

        runtimeReadiness.SetPrintWorkerRunning(true);
        try
        {
        var lastRetentionSweepUtc = DateTimeOffset.MinValue;
        while (!cancellationToken.IsCancellationRequested)
        {
            var sweepNow = DateTimeOffset.UtcNow;
            TimeSpan completedRetention;
            TimeSpan sweepInterval;
            bool hasPolicy;
            lock (retentionPolicySync)
            {
                completedRetention = completedDocumentRetention;
                sweepInterval = retentionSweepInterval;
                hasPolicy = hasReceivedPlatformRetentionPolicy;
            }

            if (hasPolicy && sweepNow - lastRetentionSweepUtc >= sweepInterval)
            {
                try
                {
                    var removed = await localQueueStore.PruneRetainedEntriesAsync(
                        sweepNow, completedRetention, pdfExportDirectory,
                        localQueueStore.EnsurePrivateTestOutputDirectory(), cancellationToken);
                    if (removed > 0)
                        logger.LogInformation("Removed {RemovedCount} expired or retained local document entries.", removed);
                }
                catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
                {
                    break;
                }
                catch (Exception exception)
                {
                    logger.LogWarning(exception, "The local document retention sweep failed; it will be retried on a later cycle.");
                }
                lastRetentionSweepUtc = sweepNow;
            }

            AgentCredentials? credentials;
            try
            {
                credentials = LoadSecureCredentials();
            }
            catch (Exception exception) when (
                exception is CryptographicException or IOException or JsonException or UnauthorizedAccessException or InvalidOperationException)
            {
                logger.LogError(exception, "The saved Agent identity could not be read. Print processing is paused until the owner repairs the local pairing.");
                await localNetworkManager.WaitForSelectionChangeOrDelayAsync(pollInterval, cancellationToken);
                continue;
            }

            if (credentials is null)
            {
                await localNetworkManager.WaitForSelectionChangeOrDelayAsync(pollInterval, cancellationToken);
                continue;
            }

            try
            {
                using var client = httpClientFactory.CreateClient("cloud");
                client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");

                // These operations can take longer than a heartbeat interval. They
                // intentionally run separately so an upload or spooler wait cannot
                // make a healthy Agent appear offline.
                await ReconcileLegacyPdfQueueJobsAsync(client, credentials, cancellationToken);

                // Reconciliation and spooler observation run concurrently without blocking
                // other printers' submissions; active in-flight job IDs are skipped explicitly.
                await ReconcileInterruptedPdfExportsAsync(client, credentials, cancellationToken);
                await RetryPendingPdfExportReceiptsAsync(client, credentials, cancellationToken);
                await ReconcileInterruptedSubmissionsAsync(client, credentials, cancellationToken);
                await RetrySpoolerReceiptsAsync(client, credentials, cancellationToken);
                await MonitorSpoolerJobsAsync(client, credentials, cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "Smart Print API is unavailable. The Agent will retry print handoff without modifying printer queues.");
            }
            catch (TaskCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                logger.LogWarning("A print handoff API request timed out. The Agent will retry.");
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Unexpected local print work error.");
            }

            runtimeReadiness.MarkPrintWorkCycle();
            var hasActiveSpoolerWork = !activeOutputJobIds.IsEmpty ||
                localQueueStore.GetSpoolerTrackingJobs().Count > 0;
            var printWorkDelay = hasActiveSpoolerWork ? activeSpoolerPollInterval : pollInterval;
            await localNetworkManager.WaitForSelectionChangeOrDelayAsync(printWorkDelay, cancellationToken);
            }
        }
        finally
        {
            runtimeReadiness.SetPrintWorkerRunning(false);
        }
    }

    private async Task RunLocalQueueHandoffLoopAsync(CancellationToken cancellationToken)
    {
        var retryDelay = TimeSpan.FromSeconds(5);
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                await localQueueStore.InitializeAsync(cancellationToken);
                break;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception exception)
            {
                logger.LogCritical(exception, "The protected local queue is not ready for cloud-document handoff. The Agent will retry automatically.");
                try { await Task.Delay(retryDelay, cancellationToken); }
                catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { return; }
                retryDelay = TimeSpan.FromSeconds(Math.Min(retryDelay.TotalSeconds * 2, 60));
            }
        }

        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                var credentials = LoadSecureCredentials();
                if (credentials is not null)
                {
                    using var client = httpClientFactory.CreateClient("cloud");
                    client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
                    var acknowledgedBefore = localQueueStore.GetAcknowledgedJobs()
                        .Select(entry => entry.JobId)
                        .ToHashSet();
                    await ProcessLocalQueueHandoffAsync(client, credentials, cancellationToken);

                    // Wake dispatch only when this handoff added new protected queue
                    // entries. Idle shops do not generate needless print-claim requests.
                    if (localQueueStore.GetAcknowledgedJobs()
                        .Any(entry => !acknowledgedBefore.Contains(entry.JobId)))
                        SignalPrintDispatch();
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "The Agent could not hand off cloud-held documents. The local handoff loop will retry automatically.");
            }
            catch (TaskCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                logger.LogWarning("The cloud-document handoff request timed out. The Agent will retry automatically.");
            }
            catch (Exception exception) when (
                exception is CryptographicException or IOException or JsonException or
                    UnauthorizedAccessException or InvalidOperationException)
            {
                logger.LogError(exception, "The saved Agent identity could not be read. Cloud-document handoff is paused until local pairing is repaired.");
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Unexpected cloud-document handoff failure. The protected local queue is retained.");
            }

            try
            {
                await WaitForLocalQueueHandoffOrDelayAsync(cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private async Task RunAuthorizedPrintDispatchLoopAsync(CancellationToken cancellationToken)
    {
        var initializationDelay = TimeSpan.FromSeconds(5);
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                await localQueueStore.InitializeAsync(cancellationToken);
                break;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception exception)
            {
                logger.LogCritical(exception, "The protected local queue is not ready for print dispatch. The dispatcher will retry automatically.");
                try { await Task.Delay(initializationDelay, cancellationToken); }
                catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { return; }
                initializationDelay = TimeSpan.FromSeconds(Math.Min(initializationDelay.TotalSeconds * 2, 60));
            }
        }

        while (!cancellationToken.IsCancellationRequested)
        {
            var claimedAndProcessedWork = false;
            try
            {
                var credentials = LoadSecureCredentials();
                if (credentials is not null)
                {
                    using var client = httpClientFactory.CreateClient("cloud");
                    client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");

                    claimedAndProcessedWork = await ProcessAuthorizedPrintJobsAsync(
                        client, credentials, cancellationToken);
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "The print dispatcher could not reach SmartPrint. It will retry automatically.");
            }
            catch (TaskCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                logger.LogWarning("The print dispatch request timed out. It will retry automatically.");
            }
            catch (Exception exception) when (
                exception is CryptographicException or IOException or JsonException or
                    UnauthorizedAccessException or InvalidOperationException)
            {
                logger.LogError(exception, "The saved Agent identity could not be read. Print dispatch is paused until the local pairing is repaired.");
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Unexpected authorised print dispatch failure. The protected queue and output safeguards remain in place.");
            }

            // Drain full claim batches immediately; only wait when no authorised
            // local document is currently claimable. A wake or 5-second fallback
            // causes a fresh durable claim, so missed notifications cannot strand work.
            if (claimedAndProcessedWork)
                continue;

            try
            {
                await WaitForPrintWorkOrDelayAsync(cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private void SignalPrintWork()
    {
        SignalLocalQueueHandoff();
        SignalPrintDispatch();
    }

    private void SignalLocalQueueHandoff() =>
        SignalSemaphore(localQueueHandoffWakeSignal);

    private void SignalPrintDispatch() =>
        SignalSemaphore(printWorkWakeSignal);

    private static void SignalSemaphore(SemaphoreSlim signal)
    {
        if (signal.CurrentCount == 0)
        {
            try { signal.Release(); }
            catch (SemaphoreFullException) { /* A pending wake already covers this notification. */ }
        }
    }

    private async Task WaitForLocalQueueHandoffOrDelayAsync(CancellationToken cancellationToken)
    {
        await WaitForSignalOrDelayAsync(
            localQueueHandoffWakeSignal.WaitAsync,
            cancellationToken);
    }

    private async Task WaitForPrintWorkOrDelayAsync(CancellationToken cancellationToken)
    {
        await WaitForSignalOrDelayAsync(
            printWorkWakeSignal.WaitAsync,
            cancellationToken);
    }

    private async Task WaitForSignalOrDelayAsync(
        Func<CancellationToken, Task> waitForSignal,
        CancellationToken cancellationToken)
    {
        using var waitCancellation = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        var wakeTask = waitForSignal(waitCancellation.Token);
        var networkOrFallbackTask = localNetworkManager.WaitForSelectionChangeOrDelayAsync(
            printWorkPollInterval, waitCancellation.Token);

        await Task.WhenAny(wakeTask, networkOrFallbackTask);
        waitCancellation.Cancel();
        try
        {
            await Task.WhenAll(wakeTask, networkOrFallbackTask);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            // The losing wait is cancelled after the first wake source wins.
        }
        cancellationToken.ThrowIfCancellationRequested();
    }

    private async Task ProcessLocalQueueHandoffAsync(
        HttpClient client,
        AgentCredentials credentials,
        CancellationToken cancellationToken)
    {
        await ReconcileStagedLocalUploadsAsync(client, credentials, cancellationToken);
        await ReconcilePendingPaymentLocalUploadsAsync(client, credentials, cancellationToken);
        await RetryPendingAcknowledgementsAsync(client, credentials, cancellationToken);

        for (var claimBatchIndex = 0; claimBatchIndex < AgentCloudHttpTiming.MaxJobClaimBatchesPerCycle; claimBatchIndex++)
        {
        using var claimResponse = await SendAgentRequestAsync(
            client,
            credentials,
            "api/v1/agent/jobs/claim",
            new { },
            cancellationToken);
        if (!claimResponse.IsSuccessStatusCode)
        {
            logger.LogWarning("Paid print job claim returned HTTP {StatusCode}.", (int)claimResponse.StatusCode);
            return;
        }

        var claim = await claimResponse.Content.ReadFromJsonAsync<AgentJobClaimResponse>(cancellationToken);
        if (claim?.Jobs is null || claim.Jobs.Count == 0)
        {
            return;
        }

        await RunBoundedAsync(
            claim.Jobs,
            maxUploadIngestionConcurrency,
            async job =>
            {
                await ProcessSingleClaimedJobAsync(client, credentials, job, cancellationToken);
                return true;
            },
            cancellationToken);
        }
    }

    private async Task ProcessSingleClaimedJobAsync(
        HttpClient client,
        AgentCredentials credentials,
        AgentClaimedJob job,
        CancellationToken cancellationToken)
    {
        {
            cancellationToken.ThrowIfCancellationRequested();
            try
            {
                var existing = localQueueStore.Find(job.Id);
                if (existing is not null)
                {
                    if (!string.Equals(existing.Sha256, job.Sha256, StringComparison.OrdinalIgnoreCase) ||
                        existing.SizeBytes != job.SizeBytes)
                    {
                        throw new InvalidDataException("The local queue already contains different content for this job ID.");
                    }

                    if (!File.Exists(existing.DocumentPath))
                    {
                        throw new FileNotFoundException("The local queue manifest exists but its protected document is missing.", existing.DocumentPath);
                    }
                    if (job.StorageMode == "LOCAL_AGENT" ||
                        existing.State is "LOCAL_UPLOAD_STAGED" or "LOCAL_UPLOAD_PENDING_PAYMENT" or "ACK_PENDING" or "ACKNOWLEDGED")
                    {
                        // An HTTPS recovery can complete the same ticket while the
                        // Agent still holds the original protected LAN copy. Promote
                        // that copy with the paid job's final print settings.
                        await localQueueStore.UpdateFromClaimAsync(job, cancellationToken);
                    }
                }
                else
                {
                    if (job.StorageMode == "LOCAL_AGENT")
                    {
                        logger.LogError("Local-only document {JobNumber} is missing from this Agent's protected queue. It will not be downloaded from the cloud.", job.JobNumber);
                        return;
                    }

                    using var transferTimeout = AgentCloudHttpTiming.CreateDocumentTransferCancellationSource(cancellationToken);
                    using var documentResponse = await SendAgentGetRequestAsync(
                        client,
                        credentials,
                        $"api/v1/agent/jobs/{job.Id}/document",
                        transferTimeout.Token,
                        AgentCloudHttpTiming.DocumentResponseCompletionOption);
                    if (!documentResponse.IsSuccessStatusCode)
                    {
                        logger.LogWarning("Job {JobNumber} document download returned HTTP {StatusCode}.", job.JobNumber, (int)documentResponse.StatusCode);
                        return;
                    }

                    var responseHash = documentResponse.Headers.TryGetValues("X-Document-SHA256", out var hashes)
                        ? hashes.FirstOrDefault()
                        : null;
                    var responseSize = documentResponse.Headers.TryGetValues("X-Document-Size", out var sizes)
                        ? sizes.FirstOrDefault()
                        : null;
                    if (!string.Equals(responseHash, job.Sha256, StringComparison.OrdinalIgnoreCase) ||
                        !long.TryParse(responseSize, out var declaredSize) ||
                        declaredSize != job.SizeBytes)
                    {
                        throw new InvalidDataException("The document response headers do not match the claimed job metadata.");
                    }

                    await using var documentStream = await documentResponse.Content.ReadAsStreamAsync(transferTimeout.Token);
                    await localQueueStore.EnqueueStreamingAsync(
                        job,
                        credentials.AgentDeviceId,
                        documentStream,
                        transferTimeout.Token);
                }

                await AcknowledgeLocalQueueReceiptAsync(
                    client,
                    credentials,
                    job.Id,
                    job.Sha256,
                    job.SizeBytes,
                    cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Could not secure paid job {JobNumber} in the local queue.", job.JobNumber);
            }
        }
    }

    private async Task RunPrivateDocumentPurgeLoopAsync(CancellationToken cancellationToken)
    {
        // Private source files are deleted immediately after the shop confirms
        // physical output. Keep this cleanup independent from the normal print
        // polling interval (which may be configured as high as five minutes).
        // The short poll means the Agent receives a server confirmation promptly
        // without delaying or duplicating ordinary print work.
        var pollInterval = TimeSpan.FromSeconds(10);
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                var credentials = LoadSecureCredentials();
                if (credentials is not null)
                {
                    using var client = httpClientFactory.CreateClient("cloud");
                    client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
                    await ReconcilePrivateDocumentPurgesAsync(client, credentials, cancellationToken);
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Private source-document cleanup check failed; the Agent will retry without delaying normal print work.");
            }

            try { await Task.Delay(pollInterval, cancellationToken); }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { break; }
        }
    }

    private async Task ReconcilePrivateDocumentPurgesAsync(
        HttpClient client,
        AgentCredentials credentials,
        CancellationToken cancellationToken)
    {
        using var response = await SendAgentGetRequestAsync(
            client, credentials, "api/v1/agent/jobs/private-purge", cancellationToken);
        if (!response.IsSuccessStatusCode)
        {
            logger.LogWarning("Private-document purge poll returned HTTP {StatusCode}; source files remain protected.", (int)response.StatusCode);
            return;
        }

        var pending = await response.Content.ReadFromJsonAsync<AgentPrivateDocumentPurgeResponse>(cancellationToken);
        // Also retry local pending acknowledgements. The API may already have
        // redacted the server record even when the previous HTTP response was
        // lost; its duplicate-ack response is idempotent and clears this marker.
        var jobIds = (pending?.JobIds ?? Array.Empty<Guid>())
            .Concat(localQueueStore.GetPrivatePurgePendingJobs().Select(entry => entry.JobId))
            .Distinct()
            .ToArray();
        if (jobIds.Length == 0) return;

        foreach (var jobId in jobIds)
        {
            cancellationToken.ThrowIfCancellationRequested();
            try
            {
                var entry = localQueueStore.Find(jobId);
                if (entry is null)
                {
                    // The server-authorised source is already absent from this Agent's queue.
                    // Acknowledge absence so the API can redact the source metadata too.
                    // Also remove a possible encrypted file/manifest temporary left by
                    // a process stop between the document write and manifest commit.
                    await localQueueStore.PurgeUnindexedPrivateSourceAsync(jobId, cancellationToken);
                    logger.LogWarning("Private job {JobId} had no queue manifest; orphaned job-specific files were removed before acknowledging the purge.", jobId);
                }
                else
                {
                    if (!entry.PrivatePrinting)
                        throw new InvalidDataException("The server requested a private purge for a non-private local queue item.");
                    if (entry.State is not ("SPOOLER_ACCEPTED" or "PRINTING" or "OUTPUT_UNCONFIRMED" or "OUTPUT_CONFIRMED" or "PRIVATE_PURGE_PENDING" or "PDF_EXPORT_REPORTED" or "TEST_OUTPUT_SOURCE_PURGED"))
                        throw new InvalidOperationException("The local job has not reached a state that permits a server-confirmed source purge.");

                    if (entry.State is "PDF_EXPORT_REPORTED" or "TEST_OUTPUT_SOURCE_PURGED")
                    {
                        // A verified test PDF is not physical output. Purge only
                        // the protected source while retaining the test artifact
                        // for its separate short retention window.
                        await localQueueStore.PurgePrivateSourceAfterConfirmedOutputAsync(jobId, cancellationToken);
                    }
                    else
                    {
                        if (entry.State is not ("OUTPUT_CONFIRMED" or "PRIVATE_PURGE_PENDING") || entry.CompletedUtc is null)
                            await localQueueStore.MarkOutputConfirmedAsync(jobId, cancellationToken);
                        await localQueueStore.PurgePrivateSourceAfterConfirmedOutputAsync(jobId, cancellationToken);
                    }
                }

                using var acknowledgement = await SendAgentRequestAsync(
                    client, credentials, $"api/v1/agent/jobs/{jobId}/private-document-purged", new { }, cancellationToken);
                if (!acknowledgement.IsSuccessStatusCode)
                {
                    logger.LogWarning("Private-document purge acknowledgement for {JobId} returned HTTP {StatusCode}; it will be retried.", jobId, (int)acknowledgement.StatusCode);
                    continue;
                }

                var current = localQueueStore.Find(jobId);
                if (current?.PrivatePurgePending == true)
                    await localQueueStore.MarkPrivatePurgeAcknowledgedAsync(jobId, cancellationToken);
                logger.LogInformation("Confirmed private source-document removal for job {JobId}.", jobId);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Private source-document removal for job {JobId} could not be completed; the next Agent poll will retry.", jobId);
            }
        }
    }

    private async Task ReconcileStagedLocalUploadsAsync(
        HttpClient client,
        AgentCredentials credentials,
        CancellationToken cancellationToken)
    {
        var entries = localQueueStore.GetStagedLocalUploads();
        foreach (var batch in entries.Chunk(AgentCloudHttpTiming.LocalUploadStatusBatchSize))
        {
            cancellationToken.ThrowIfCancellationRequested();
            try
            {
                using var response = await SendAgentRequestAsync(
                    client,
                    credentials,
                    "api/v1/agent/local-uploads/status-batch",
                    new AgentLocalUploadStatusBatchRequest(batch.Select(entry => entry.JobId).ToArray()),
                    cancellationToken);
                if (!response.IsSuccessStatusCode)
                {
                    logger.LogWarning(
                        "Batch status for {Count} staged local uploads returned HTTP {StatusCode}; all protected files are retained.",
                        batch.Length, (int)response.StatusCode);
                    continue;
                }

                var result = await response.Content.ReadFromJsonAsync<AgentLocalUploadStatusBatchResponse>(cancellationToken);
                var statuses = result?.Items?.ToDictionary(item => item.JobId);
                if (statuses is null)
                {
                    logger.LogWarning("Batch status response for staged local uploads was empty; all protected files are retained.");
                    continue;
                }

                foreach (var entry in batch)
                {
                    if (!statuses.TryGetValue(entry.JobId, out var status))
                    {
                        logger.LogWarning("No batch status was returned for staged upload {JobNumber}; its protected file is retained.", entry.JobNumber);
                        continue;
                    }

                    if (status.Completed)
                    {
                        await localQueueStore.MarkLocalUploadFinalizedAsync(entry.JobId, cancellationToken);
                    }
                    else if (status.ExpiresUtc <= DateTimeOffset.UtcNow &&
                             await localQueueStore.DeleteExpiredLocalUploadAsync(
                                 entry.JobId, DateTimeOffset.UtcNow, cancellationToken))
                    {
                        logger.LogInformation("Removed expired unfinalised local upload {JobNumber} from the protected queue.", entry.JobNumber);
                    }
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception,
                    "Could not reconcile a batch of {Count} staged local uploads; their protected files are retained.",
                    batch.Length);
            }
        }
    }

    private async Task ReconcilePendingPaymentLocalUploadsAsync(
        HttpClient client,
        AgentCredentials credentials,
        CancellationToken cancellationToken)
    {
        var entries = localQueueStore.GetPendingPaymentLocalUploads();
        foreach (var batch in entries.Chunk(AgentCloudHttpTiming.LocalUploadStatusBatchSize))
        {
            cancellationToken.ThrowIfCancellationRequested();
            try
            {
                using var response = await SendAgentRequestAsync(
                    client,
                    credentials,
                    "api/v1/agent/local-uploads/status-batch",
                    new AgentLocalUploadStatusBatchRequest(batch.Select(entry => entry.JobId).ToArray()),
                    cancellationToken);
                if (!response.IsSuccessStatusCode)
                {
                    logger.LogWarning(
                        "Batch status for {Count} pending-payment local uploads returned HTTP {StatusCode}; all protected files are retained.",
                        batch.Length, (int)response.StatusCode);
                    continue;
                }

                var result = await response.Content.ReadFromJsonAsync<AgentLocalUploadStatusBatchResponse>(cancellationToken);
                var statuses = result?.Items?.ToDictionary(item => item.JobId);
                if (statuses is null)
                {
                    logger.LogWarning("Batch status response for pending-payment uploads was empty; all protected files are retained.");
                    continue;
                }

                foreach (var entry in batch)
                {
                    if (!statuses.TryGetValue(entry.JobId, out var status))
                    {
                        logger.LogWarning("No batch status was returned for pending-payment upload {JobNumber}; its protected file is retained.", entry.JobNumber);
                        continue;
                    }

                    if (status.SafeToDelete && status.DeleteAfterUtc is DateTimeOffset deleteAfterUtc &&
                        deleteAfterUtc <= DateTimeOffset.UtcNow)
                    {
                        await localQueueStore.DeleteExpiredPendingPaymentUploadAsync(
                            entry.JobId, deleteAfterUtc, DateTimeOffset.UtcNow, cancellationToken);
                        logger.LogInformation("Removed terminal pending-payment local upload {JobNumber} after the platform retention deadline.", entry.JobNumber);
                    }
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception,
                    "Could not reconcile a batch of {Count} pending-payment local uploads; their protected files are retained.",
                    batch.Length);
            }
        }
    }

    private async Task RetryPendingAcknowledgementsAsync(
        HttpClient client,
        AgentCredentials credentials,
        CancellationToken cancellationToken)
    {
        foreach (var entry in localQueueStore.GetPendingAcknowledgements())
        {
            cancellationToken.ThrowIfCancellationRequested();
            await AcknowledgeLocalQueueReceiptAsync(
                client,
                credentials,
                entry.JobId,
                entry.Sha256,
                entry.SizeBytes,
                cancellationToken);
        }
    }

    private async Task AcknowledgeLocalQueueReceiptAsync(
        HttpClient client,
        AgentCredentials credentials,
        Guid jobId,
        string sha256,
        long sizeBytes,
        CancellationToken cancellationToken)
    {
        using var response = await SendAgentRequestAsync(
            client,
            credentials,
            $"api/v1/agent/jobs/{jobId}/received",
            new AgentJobReceivedRequest(sha256, sizeBytes),
            cancellationToken);
        if (response.IsSuccessStatusCode)
        {
            await localQueueStore.MarkAcknowledgedAsync(jobId, cancellationToken);
            logger.LogInformation("Job {JobId} is stored in the protected local queue. Physical printing has not been started.", jobId);
            return;
        }

        logger.LogWarning("Local queue receipt for job {JobId} was not acknowledged (HTTP {StatusCode}); it will be retried.", jobId, (int)response.StatusCode);
    }


    private async Task ReconcileInterruptedSubmissionsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        foreach (var entry in localQueueStore.GetInterruptedSubmissions())
        {
            ct.ThrowIfCancellationRequested();
            if (activeOutputJobIds.ContainsKey(entry.JobId)) continue;
            try
            {
                if (string.IsNullOrWhiteSpace(entry.QueueName) || string.IsNullOrWhiteSpace(entry.SpoolerJobName))
                {
                    await localQueueStore.MarkOutputUnconfirmedAsync(entry.JobId, "INTERRUPTED_PRINT_METADATA_MISSING", ct);
                    await ReportOutputUnconfirmedAsync(client, credentials, entry.JobId, "INTERRUPTED_PRINT_METADATA_MISSING", "The local manifest is missing its printer queue or spooler name.", ct);
                    continue;
                }
                var found = await isolatedWindowsPrintExecutor.FindJobByDocumentNameAsync(entry.QueueName, entry.SpoolerJobName, ct);
                if (found is null)
                {
                    await localQueueStore.MarkOutputUnconfirmedAsync(entry.JobId, "AGENT_RESTART_DURING_PRINT_SUBMISSION", ct);
                    await ReportOutputUnconfirmedAsync(client, credentials, entry.JobId, "AGENT_RESTART_DURING_PRINT_SUBMISSION", "The agent restarted after submission began and no matching spooler job remains. Automatic retry is disabled.", ct);
                    continue;
                }
                await localQueueStore.MarkSpoolerAcceptedAsync(entry.JobId, found.JobId, entry.SpoolerJobName, ct);
                await ReportSpoolerAcceptedAsync(client, credentials, entry.JobId, found.JobId, entry.SpoolerJobName, found.Status, ct);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex) { logger.LogError(ex, "Could not reconcile interrupted submission for {JobNumber}.", entry.JobNumber); }
        }
    }

    private async Task RetrySpoolerReceiptsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        foreach (var entry in localQueueStore.GetSpoolerTrackingJobs())
        {
            ct.ThrowIfCancellationRequested();
            if (activeOutputJobIds.ContainsKey(entry.JobId)) continue;
            if (entry.State != "SPOOLER_ACCEPTED" ||
                entry.SpoolerJobId is not > 0 ||
                string.IsNullOrWhiteSpace(entry.SpoolerJobName))
                continue;
            await ReportSpoolerAcceptedAsync(client, credentials, entry.JobId, entry.SpoolerJobId.Value, entry.SpoolerJobName, entry.SpoolerStatus ?? "QUEUED", ct);
        }
    }

    private async Task<bool> ProcessAuthorizedPrintJobsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        var acknowledgedJobs = localQueueStore.GetAcknowledgedJobs();
        var batch = AgentLocalQueueBatchSelector.SelectNext(acknowledgedJobs, ref printClaimBatchOffset, 100);
        var proofs = batch.Select(x => new AgentLocalQueueProof(x.JobId, x.Sha256, x.SizeBytes)).ToArray();
        if (proofs.Length == 0) return false;
        using var response = await SendAgentRequestAsync(client, credentials, "api/v1/agent/jobs/print-claim", new AgentPrintClaimRequest(proofs), ct);
        if (!response.IsSuccessStatusCode)
        {
            logger.LogWarning("Print dispatch claim returned HTTP {StatusCode}.", (int)response.StatusCode);
            return false;
        }
        var result = await response.Content.ReadFromJsonAsync<AgentPrintClaimResponse>(ct);
        if (result?.Jobs is null || result.Jobs.Count == 0) return false;

        // Preserve FIFO order within each Windows queue while independent printers
        // submit concurrently. This limit protects the shop computer and spooler.
        var lanes = AgentPrintLaneSelector.GroupByQueue(result.Jobs);
        using var laneGate = new SemaphoreSlim(maxConcurrentPrinterLanes, maxConcurrentPrinterLanes);
        var laneTasks = lanes.Select(async lane =>
        {
            await laneGate.WaitAsync(ct);
            try
            {
                foreach (var job in lane)
                {
                    ct.ThrowIfCancellationRequested();
                    await ProcessAuthorizedPrintJobAsync(client, credentials, job, ct);
                }
            }
            finally
            {
                laneGate.Release();
            }
        }).ToArray();

        await Task.WhenAll(laneTasks);
        return true;
    }

    private async Task ProcessAuthorizedPrintJobAsync(
        HttpClient client,
        AgentCredentials credentials,
        AgentPrintClaimedJob job,
        CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        var queueKey = string.IsNullOrWhiteSpace(job.QueueName) ? "__default__" : job.QueueName.Trim();
        var queueGate = printerQueueGates.GetOrAdd(queueKey, static _ => new SemaphoreSlim(1, 1));
        await queueGate.WaitAsync(ct);
        activeOutputJobIds[job.Id] = 0;
        try
        {
        var entry = localQueueStore.Find(job.Id);
        var isPdfExport = AgentOutputModeRules.IsPdfExport(job.OutputMode);
        var canResumeAfterVerifiedAbsence = entry is not null && !isPdfExport &&
            entry.State == "OUTPUT_UNCONFIRMED" &&
            entry.FailureCode == "SPOOLER_JOB_NO_LONGER_VISIBLE" &&
            entry.SpoolerStatus == "OUTPUT_UNCONFIRMED" &&
            entry.SpoolerJobId is > 0 &&
            entry.SpoolerPagesPrinted == 0 &&
            entry.SpoolerTotalPages > 0;
        var localStateValid = entry is not null &&
            (entry.State == "ACKNOWLEDGED" ||
             (isPdfExport && entry.State == "OUTPUT_UNCONFIRMED") ||
             canResumeAfterVerifiedAbsence);
        if (entry is null || !localStateValid ||
            !string.Equals(entry.QueueName, job.QueueName, StringComparison.OrdinalIgnoreCase) ||
            string.IsNullOrWhiteSpace(job.SpoolerJobName))
        {
            await ReportOutputUnconfirmedAsync(client, credentials, job.Id, "LOCAL_QUEUE_PROOF_MISMATCH", "The local queue item no longer matches the output assignment.", CancellationToken.None);
            return;
        }

        try
        {
            // The server can only return this job after the shop explicitly
            // authorised a zero-page retry. Reset the local manifest only now,
            // after that durable server claim, never merely because the queue vanished.
            if (canResumeAfterVerifiedAbsence)
                await localQueueStore.PreparePhysicalOutputRetryAsync(job.Id, job.SpoolerJobName, ct);

            var rejectedPages = job.RejectedPageNumbers ?? Array.Empty<int>();
            await localQueueStore.UpdateRejectedPagesAsync(job.Id, rejectedPages, ct);
            entry = localQueueStore.Find(job.Id)
                ?? throw new FileNotFoundException("The local print job disappeared before output.");

            if (isPdfExport)
            {
                var privateTestOutput = entry.PrivatePrinting;
                var exportDirectory = privateTestOutput
                    ? localQueueStore.EnsurePrivateTestOutputDirectory()
                    : pdfExportDirectory;
                var exportEntry = entry with { OutputMode = PrinterOutputModeRules.PdfExport, RejectedPageNumbers = rejectedPages };
                var destination = printExecutor.GetPdfExportPath(exportEntry, exportDirectory);
                await localQueueStore.MarkPdfExportStartedAsync(job.Id, destination, ct);
                var exportResult = await isolatedWindowsPrintExecutor.ExportPdfAsync(
                    job.Id, credentials.AgentDeviceId, destination, exportDirectory, ct);

                var receipt = exportResult.Receipt;
                await localQueueStore.MarkPdfExportedAsync(job.Id, receipt, ct);
                await ReportPdfExportedAsync(client, credentials, job.Id, receipt, ct);
                logger.LogInformation(
                    privateTestOutput
                        ? "Private test output for {JobNumber} was saved locally as {FileName}; it is not physical fulfilment. The protected source remains pending platform-authorised cleanup."
                        : "Job {JobNumber} was exported as {FileName} to {OutputPath} using {ExportMethod}; spooler job {SpoolerJobId}.",
                    job.JobNumber, receipt.FileName, receipt.OutputPath, exportResult.Method, exportResult.SpoolerJobId);
                return;
            }

            await localQueueStore.MarkSubmissionStartedAsync(job.Id, job.SpoolerJobName, ct, job.OutputMode);
            var printEntry = entry with
            {
                OutputMode = job.OutputMode,
                SpoolerJobName = job.SpoolerJobName,
                RejectedPageNumbers = rejectedPages
            };
            // The isolated child calls this only after document preparation and
            // immediately before StartDoc. The child blocks until this server check
            // returns ALLOW; failures are DENY and never reach the Windows spooler.
            var spoolerReceipt = await isolatedWindowsPrintExecutor.PrintAsync(
                printEntry,
                credentials.AgentDeviceId,
                ct,
                async authorizationCt =>
                {
                    using var authorization = await SendAgentRequestAsync(
                        client, credentials,
                        $"api/v1/agent/jobs/{job.Id}/authorize-spooler-submission",
                        new { spoolerJobName = job.SpoolerJobName },
                        authorizationCt);
                    return authorization.IsSuccessStatusCode;
                });

            await localQueueStore.MarkSpoolerAcceptedAsync(job.Id, spoolerReceipt.JobId, spoolerReceipt.DocumentName, ct);
            await ReportSpoolerAcceptedAsync(client, credentials, job.Id, spoolerReceipt.JobId, spoolerReceipt.DocumentName, "QUEUED", ct);
        }
        catch (PrintExecutionBlockedException ex)
        {
            await localQueueStore.MarkReadyAfterBlockedAsync(job.Id, ex.ReasonCode, CancellationToken.None);
            await ReportPrintBlockedAsync(client, credentials, job.Id, job.SpoolerJobName, ex.ReasonCode, ex.Message, CancellationToken.None);
            logger.LogWarning(ex, "Pre-submission output block for {JobNumber}.", job.JobNumber);
        }
        catch (PrintSubmissionUncertainException ex)
        {
            await localQueueStore.MarkOutputUnconfirmedAsync(
                job.Id, ex.ReasonCode, CancellationToken.None,
                isPdfExport ? PrinterOutputModeRules.PdfExport : null);
            await ReportOutputUnconfirmedAsync(client, credentials, job.Id, ex.ReasonCode, ex.Message, CancellationToken.None);
            logger.LogError(ex, "Uncertain output for {JobNumber}; no automatic retry.", job.JobNumber);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            try
            {
                await localQueueStore.MarkOutputUnconfirmedAsync(
                    job.Id, "AGENT_STOPPED_DURING_OUTPUT", CancellationToken.None,
                    isPdfExport ? PrinterOutputModeRules.PdfExport : null);
            }
            catch (Exception persistError) { logger.LogCritical(persistError, "Could not persist interrupted output state."); }
            await ReportOutputUnconfirmedAsync(client, credentials, job.Id, "AGENT_STOPPED_DURING_OUTPUT", "The agent stopped during output. Inspect the saved PDF or physical printer output before retrying.", CancellationToken.None);
            throw;
        }
        catch (Exception ex)
        {
            try
            {
                await localQueueStore.MarkOutputUnconfirmedAsync(
                    job.Id, isPdfExport ? "PDF_EXPORT_OUTCOME_UNCERTAIN" : "UNEXPECTED_PRINT_EXECUTION_ERROR",
                    CancellationToken.None, isPdfExport ? PrinterOutputModeRules.PdfExport : null);
            }
            catch (Exception persistError) { logger.LogCritical(persistError, "Could not persist uncertain output state."); }
            await ReportOutputUnconfirmedAsync(
                client, credentials, job.Id,
                isPdfExport ? "PDF_EXPORT_OUTCOME_UNCERTAIN" : "UNEXPECTED_PRINT_EXECUTION_ERROR",
                ex.Message, CancellationToken.None);
            logger.LogError(ex, "Unexpected output execution error for {JobNumber}; no automatic retry.", job.JobNumber);
        }
        }
        finally
        {
            activeOutputJobIds.TryRemove(job.Id, out _);
            queueGate.Release();
        }
    }

    private async Task ReconcileLegacyPdfQueueJobsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        foreach (var entry in localQueueStore.GetLegacyPdfQueueJobs())
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                await localQueueStore.MarkOutputUnconfirmedAsync(
                    entry.JobId, "LEGACY_MICROSOFT_PDF_DIALOG_INTERRUPTED", ct,
                    PrinterOutputModeRules.PdfExport);
                await ReportOutputUnconfirmedAsync(
                    client, credentials, entry.JobId, "LEGACY_MICROSOFT_PDF_DIALOG_INTERRUPTED",
                    "The previous Microsoft Print to PDF attempt used an interactive Windows Save As dialog and cannot be reconciled by the background service. Confirm that no PDF was saved before retrying with direct PDF export.",
                    ct);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex) { logger.LogError(ex, "Could not reconcile legacy PDF printer job {JobNumber}.", entry.JobNumber); }
        }
    }

    private async Task ReconcileInterruptedPdfExportsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        foreach (var entry in localQueueStore.GetPdfExportRecoveryJobs())
        {
            ct.ThrowIfCancellationRequested();
            if (activeOutputJobIds.ContainsKey(entry.JobId)) continue;
            try
            {
                if (string.IsNullOrWhiteSpace(entry.OutputFilePath)) continue;
                if (File.Exists(entry.OutputFilePath))
                {
                    var receipt = printExecutor.ReadExistingPdfExport(entry.OutputFilePath);
                    await localQueueStore.MarkPdfExportedAsync(entry.JobId, receipt, ct);
                    await ReportPdfExportedAsync(client, credentials, entry.JobId, receipt, ct);
                }
                else
                {
                    await localQueueStore.MarkPdfExportReadyToRetryAsync(entry.JobId, ct);
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex)
            {
                logger.LogError(ex, "Could not reconcile PDF export for {JobNumber}; no automatic overwrite will occur.", entry.JobNumber);
            }
        }
    }

    private async Task RetryPendingPdfExportReceiptsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        foreach (var entry in localQueueStore.GetPendingPdfExportReceipts())
        {
            ct.ThrowIfCancellationRequested();
            if (activeOutputJobIds.ContainsKey(entry.JobId)) continue;
            if (string.IsNullOrWhiteSpace(entry.OutputFilePath) ||
                string.IsNullOrWhiteSpace(entry.OutputFileName) ||
                string.IsNullOrWhiteSpace(entry.OutputFileSha256) ||
                entry.OutputFileSizeBytes is not > 0) continue;
            await ReportPdfExportedAsync(client, credentials, entry.JobId,
                new PdfExportReceipt(entry.OutputFileName, entry.OutputFilePath,
                    entry.OutputFileSizeBytes.Value, entry.OutputFileSha256), ct);
        }
    }

    private async Task ReportPdfExportedAsync(
        HttpClient client, AgentCredentials credentials, Guid jobId, PdfExportReceipt receipt, CancellationToken ct)
    {
        var entry = localQueueStore.Find(jobId);
        using var response = entry?.PrivatePrinting == true
            ? await SendAgentRequestAsync(
                client, credentials, $"api/v1/agent/jobs/{jobId}/private-test-output",
                new AgentPrivateTestOutputRequest(receipt.FileName, receipt.SizeBytes, receipt.Sha256), ct)
            : await SendAgentRequestAsync(
                client, credentials, $"api/v1/agent/jobs/{jobId}/pdf-exported",
                new AgentPdfExportedRequest(receipt.FileName, receipt.OutputPath, receipt.SizeBytes, receipt.Sha256), ct);
        if (response.IsSuccessStatusCode)
        {
            if (entry?.State == "PDF_EXPORTED")
                await localQueueStore.MarkPdfExportReceiptReportedAsync(jobId, ct);
        }
        else logger.LogWarning("PDF output receipt for {JobId} returned HTTP {StatusCode}; it will be retried.", jobId, (int)response.StatusCode);
    }

    private static string ResolvePdfExportDirectory(IConfiguration configuration)
    {
        var configured = configuration["Agent:PdfExportDirectory"];
        if (!string.IsNullOrWhiteSpace(configured))
            return Path.GetFullPath(Environment.ExpandEnvironmentVariables(configured.Trim()));
        var publicDocuments = Environment.GetFolderPath(Environment.SpecialFolder.CommonDocuments);
        if (string.IsNullOrWhiteSpace(publicDocuments))
            publicDocuments = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "QRtoPrint", "Exports");
        return Path.Combine(publicDocuments, "QRtoPrint Exports");
    }

    private async Task MonitorSpoolerJobsAsync(HttpClient client, AgentCredentials credentials, CancellationToken ct)
    {
        foreach (var entry in localQueueStore.GetSpoolerTrackingJobs())
        {
            ct.ThrowIfCancellationRequested();
            if (activeOutputJobIds.ContainsKey(entry.JobId)) continue;
            if (entry.SpoolerJobId is not > 0 || string.IsNullOrWhiteSpace(entry.QueueName)) continue;

            try
            {
                var found = await isolatedWindowsPrintExecutor.GetJobAsync(entry.QueueName, entry.SpoolerJobId.Value, ct);
                if (found is null)
                {
                    await localQueueStore.MarkOutputUnconfirmedAsync(entry.JobId, "SPOOLER_JOB_NO_LONGER_VISIBLE", ct);
                    if (await ReportOutputUnconfirmedAsync(client, credentials, entry.JobId, "SPOOLER_JOB_NO_LONGER_VISIBLE", "Windows no longer lists the spooler job; check actual paper output.", ct))
                        await localQueueStore.MarkSpoolerJobAbsentAsync(entry.JobId, ct);
                    continue;
                }

                // Report the real Windows state. RETAINED alone must never be
                // coerced to PRINTED; only JOB_STATUS_PRINTED maps to PRINTED.
                await localQueueStore.UpdateSpoolerStatusAsync(entry.JobId, found.Status, ct, found.PagesPrinted, found.TotalPages);
                await ReportSpoolerStatusAsync(
                    client, credentials, entry.JobId, found.JobId,
                    found.Status, found.PagesPrinted, found.TotalPages, ct);
            }
            catch (Win32Exception exception)
            {
                logger.LogWarning(exception, "Could not inspect Windows print job {SpoolerJobId}.", entry.SpoolerJobId);
                try
                {
                    await localQueueStore.UpdateSpoolerStatusAsync(entry.JobId, "PRINTER_UNAVAILABLE", ct);
                    await ReportSpoolerStatusAsync(
                        client, credentials, entry.JobId, entry.SpoolerJobId.Value,
                        "PRINTER_UNAVAILABLE", 0, 0, ct);
                }
                catch (OperationCanceledException) when (ct.IsCancellationRequested)
                {
                    throw;
                }
                catch (Exception reportException)
                {
                    logger.LogWarning(reportException, "Could not report printer-unavailable state for {JobNumber}.", entry.JobNumber);
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Spooler status monitoring failed for {JobNumber}.", entry.JobNumber);
            }
        }
    }

    private async Task RunDiagnosticReconciliationLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var credentials = LoadSecureCredentials();
                var jobIds = localQueueStore.GetPendingDiagnosticReconciliationJobIds();
                if (credentials is not null && jobIds.Count > 0)
                {
                    using var client = httpClientFactory.CreateClient("cloud");
                    client.BaseAddress = new Uri(credentials.ApiBaseUrl.TrimEnd('/') + "/");
                    using var response = await SendAgentRequestAsync(
                        client,
                        credentials,
                        "api/v1/agent/jobs/diagnostics/reconcile",
                        new AgentPrinterDiagnosticReconciliationRequest(jobIds),
                        ct);
                    if (response.IsSuccessStatusCode)
                    {
                        var reconciliation = await response.Content.ReadFromJsonAsync<AgentPrinterDiagnosticReconciliationResponse>(ct);
                        foreach (var jobId in reconciliation?.ConfirmedJobIds.Distinct() ?? Array.Empty<Guid>())
                        {
                            ct.ThrowIfCancellationRequested();
                            var entry = localQueueStore.Find(jobId);
                            if (entry is null || entry.Origin != "PRINTER_DIAGNOSTIC")
                                continue;
                            await localQueueStore.MarkOutputConfirmedAsync(jobId, ct);
                        }
                    }
                    else
                    {
                        logger.LogWarning("Diagnostic completion reconciliation returned HTTP {StatusCode}; protected local files remain queued.", (int)response.StatusCode);
                    }
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "The Agent could not reconcile terminal diagnostic results; it will retry.");
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Diagnostic completion reconciliation failed; protected files remain queued for retry.");
            }

            try { await Task.Delay(pollInterval, ct); }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { break; }
        }
    }

    private async Task RunPrivateSpoolerCleanupLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await ProcessPendingPrivateSpoolerCleanupAsync(ct);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Private spooler cleanup cycle failed; pending queue records will be retried.");
            }

            try { await Task.Delay(pollInterval, ct); }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { break; }
        }
    }

    private async Task ProcessPendingPrivateSpoolerCleanupAsync(CancellationToken ct)
    {
        // Self-heal a transient failure between spooler acceptance and writing
        // the independent cleanup record. The scan is limited to private jobs
        // that still have a local manifest; it never reads or stores document data.
        foreach (var candidate in localQueueStore.GetPrivateSpoolerCleanupCandidates())
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                await localQueueStore.EnsurePrivateSpoolerCleanupTrackedAsync(
                    candidate.JobId, candidate.QueueName, candidate.SpoolerJobId!.Value, ct);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                logger.LogWarning(
                    exception,
                    "Could not restore the private spooler cleanup record for queue {QueueName}; it will be retried.",
                    candidate.QueueName);
            }
        }

        foreach (var cleanup in localQueueStore.GetPendingPrivateSpoolerCleanupEntries())
        {
            ct.ThrowIfCancellationRequested();
            var attemptRecorded = false;
            try
            {
                var found = await isolatedWindowsPrintExecutor.GetJobAsync(cleanup.QueueName, cleanup.SpoolerJobId, ct);
                if (found is null)
                {
                    // The spooler no longer exposes this job. This is the only
                    // condition that allows removal of the content-free retry record.
                    await localQueueStore.CompletePrivateSpoolerCleanupAsync(cleanup.JobId, ct);
                    continue;
                }

                if (!WindowsPrintExecutor.ShouldReleaseRetainedPrivateJob(found.StatusFlags))
                    continue; // Release only after Windows explicitly reports PRINTED; preserve held/uncertain jobs.

                await localQueueStore.RecordPrivateSpoolerCleanupAttemptAsync(cleanup.JobId, ct);
                attemptRecorded = true;
                await isolatedWindowsPrintExecutor.ReleaseRetainedJobAsync(cleanup.QueueName, cleanup.SpoolerJobId, ct);

                var remaining = await isolatedWindowsPrintExecutor.GetJobAsync(cleanup.QueueName, cleanup.SpoolerJobId, ct);
                if (remaining is null)
                {
                    await localQueueStore.CompletePrivateSpoolerCleanupAsync(cleanup.JobId, ct);
                    continue;
                }

                // A released, still-visible job may now be printing or waiting for
                // printer readiness. Keep its minimal record and recheck next cycle.
                logger.LogInformation(
                    "Released a retained private spooler job; Windows still reports it in queue {QueueName} as {Status}. Cleanup remains pending.",
                    cleanup.QueueName, remaining.Status);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception exception)
            {
                if (!attemptRecorded)
                {
                    try { await localQueueStore.RecordPrivateSpoolerCleanupAttemptAsync(cleanup.JobId, ct); }
                    catch (Exception recordException)
                    {
                        logger.LogWarning(recordException, "Could not update the private spooler cleanup retry record for queue {QueueName}.", cleanup.QueueName);
                    }
                }
                logger.LogWarning(
                    exception,
                    "Could not release or verify retained private spooler job {SpoolerJobId} in queue {QueueName}; the content-free cleanup record will be retried.",
                    cleanup.SpoolerJobId, cleanup.QueueName);
            }
        }
    }

    private async Task ReportSpoolerStatusAsync(
        HttpClient client,
        AgentCredentials credentials,
        Guid jobId,
        int spoolerJobId,
        string spoolerStatus,
        int pagesPrinted,
        int totalPages,
        CancellationToken ct)
    {
        using var response = await SendAgentRequestAsync(
            client, credentials, $"api/v1/agent/jobs/{jobId}/spooler-status",
            new AgentSpoolerStatusRequest(spoolerJobId, spoolerStatus, pagesPrinted, totalPages), ct);
        if (!response.IsSuccessStatusCode)
        {
            logger.LogWarning("Spooler status for {JobId} returned HTTP {StatusCode}.", jobId, (int)response.StatusCode);
            return;
        }

        var cloudState = await response.Content.ReadFromJsonAsync<AgentCloudSpoolerStatusResponse>(ct);
        if (cloudState?.Status == "COMPLETED" ||
            (cloudState?.Status == "TEST_OUTPUT_READY" && localQueueStore.Find(jobId)?.PrivatePrinting != true))
            await localQueueStore.MarkOutputConfirmedAsync(jobId, ct);
    }

    private async Task ReportSpoolerAcceptedAsync(HttpClient client, AgentCredentials credentials, Guid jobId, int spoolerId, string spoolerName, string status, CancellationToken ct)
    {
        using var response = await SendAgentRequestAsync(client, credentials, $"api/v1/agent/jobs/{jobId}/spooler-accepted",
            new AgentSpoolerAcceptedRequest(spoolerId, spoolerName, status), ct);
        if (!response.IsSuccessStatusCode)
        {
            logger.LogWarning("Spooler acceptance for {JobId} returned HTTP {StatusCode}; will retry.", jobId, (int)response.StatusCode);
            return;
        }
        var cloudState = await response.Content.ReadFromJsonAsync<AgentCloudSpoolerStatusResponse>(ct);
        if (cloudState?.Status == "COMPLETED")
            await localQueueStore.MarkOutputConfirmedAsync(jobId, ct);
    }

    private async Task ReportPrintBlockedAsync(HttpClient client, AgentCredentials credentials, Guid jobId, string spoolerJobName, string code, string message, CancellationToken ct)
    {
        using var response = await SendAgentRequestAsync(client, credentials, $"api/v1/agent/jobs/{jobId}/print-blocked",
            new { reasonCode = code, message = message.Length > 300 ? message[..300] : message, spoolerJobName }, ct);
        if (!response.IsSuccessStatusCode)
        {
            logger.LogWarning("Print block for {JobId} returned HTTP {StatusCode}.", jobId, (int)response.StatusCode);
            return;
        }

        var cloudState = await response.Content.ReadFromJsonAsync<AgentCloudSpoolerStatusResponse>(ct);
        if (cloudState?.Status == "COMPLETED")
            await localQueueStore.MarkOutputConfirmedAsync(jobId, ct);
    }

    private async Task<bool> ReportOutputUnconfirmedAsync(HttpClient client, AgentCredentials credentials, Guid jobId, string code, string message, CancellationToken ct)
    {
        var localEntry = localQueueStore.Find(jobId);
        using var response = await SendAgentRequestAsync(client, credentials, $"api/v1/agent/jobs/{jobId}/output-unconfirmed",
            new
            {
                reasonCode = code,
                message = message.Length > 300 ? message[..300] : message,
                pagesPrinted = localEntry?.SpoolerPagesPrinted,
                totalPages = localEntry?.SpoolerTotalPages,
                spoolerJobName = localEntry?.SpoolerJobName
            }, ct);
        if (!response.IsSuccessStatusCode)
        {
            logger.LogWarning("Output reconciliation for {JobId} returned HTTP {StatusCode}.", jobId, (int)response.StatusCode);
            return false;
        }
        var cloudState = await response.Content.ReadFromJsonAsync<AgentCloudSpoolerStatusResponse>(ct);
        if (cloudState?.Status == "COMPLETED")
            await localQueueStore.MarkOutputConfirmedAsync(jobId, ct);
        return true;
    }

    private async Task<bool> RejectPermanentPrivateRelayCompletionAsync(
        HttpClient client,
        AgentCredentials credentials,
        AgentPrivateRelayItem ticket,
        HttpResponseMessage completion,
        CancellationToken cancellationToken)
    {
        if (!PrivateRelayCompletionFailureRules.IsPermanentDocumentRejection(completion.StatusCode))
            return false;

        string? failureCode = null;
        try
        {
            var body = await completion.Content.ReadAsStringAsync(cancellationToken);
            using var payload = JsonDocument.Parse(body);
            if (payload.RootElement.ValueKind == JsonValueKind.Object &&
                payload.RootElement.TryGetProperty("code", out var codeElement) &&
                codeElement.ValueKind == JsonValueKind.String)
                failureCode = codeElement.GetString();
        }
        catch (JsonException)
        {
            // The status code is authoritative; malformed details use a safe
            // generic customer message rather than retrying an invalid document.
        }

        var customerMessage = PrivateRelayCompletionFailureRules.CustomerMessage(failureCode);
        using var rejection = await SendAgentRequestAsync(
            client, credentials,
            $"api/v1/agent/private-relays/{ticket.TicketId:D}/reject",
            new AgentPrivateRelayRejectRequest("document_not_supported", customerMessage),
            cancellationToken);
        if (!rejection.IsSuccessStatusCode)
        {
            logger.LogWarning(
                "Permanent validation rejection for private relay {JobNumber} could not be recorded (HTTP {StatusCode}); its protected local copy remains available for retry.",
                ticket.JobNumber, (int)rejection.StatusCode);
            return false;
        }

        // This ticket can no longer become a paid/printable job. Erase only its
        // LOCAL_UPLOAD_STAGED protected copy; the store refuses to remove any
        // finalized or otherwise transitioned queue entry.
        var erased = await localQueueStore.DeleteRejectedLocalUploadAsync(ticket.PrintJobId, cancellationToken);
        logger.LogWarning(
            "Private relay {JobNumber} was rejected by document validation ({FailureCode}); protected staged copy erased: {Erased}.",
            ticket.JobNumber, failureCode ?? "unknown_validation_error", erased);
        return true;
    }

    private async Task ReportPrivateRelayStageAsync(
        HttpClient client,
        AgentCredentials credentials,
        Guid ticketId,
        string stage,
        CancellationToken cancellationToken)
    {
        try
        {
            using var response = await SendAgentRequestAsync(
                client, credentials,
                $"api/v1/agent/private-relays/{ticketId:D}/stage",
                new { stage },
                cancellationToken);
            if (!response.IsSuccessStatusCode)
                logger.LogDebug("Private relay stage {Stage} for ticket {TicketId} returned HTTP {StatusCode}; processing continues safely.",
                    stage, ticketId, (int)response.StatusCode);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception exception)
        {
            // Telemetry must never block or duplicate the protected local staging
            // operation. The durable API stage simply remains at its last update.
            logger.LogDebug(exception, "Private relay stage {Stage} for ticket {TicketId} could not be reported.", stage, ticketId);
        }
    }

    private static async Task<HttpResponseMessage> SendAgentGetRequestAsync(
        HttpClient client,
        AgentCredentials credentials,
        string path,
        CancellationToken cancellationToken,
        HttpCompletionOption completionOption = HttpCompletionOption.ResponseContentRead)
    {
        for (var attempt = 0; attempt < 2; attempt++)
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, path);
            request.Headers.Add("X-Print-Agent-Id", credentials.AgentDeviceId.ToString());
            request.Headers.Add("X-Print-Agent-Secret", credentials.AgentSecret);
            var response = await client.SendAsync(request, completionOption, cancellationToken);
            var retryDelay = GetRateLimitRetryDelay(response);
            if (attempt == 0 && retryDelay is TimeSpan delay)
            {
                // The Agent API filter returns 429 before the endpoint handler runs.
                // Retrying this specific response is safe and does not repeat a write.
                response.Dispose();
                await Task.Delay(delay, cancellationToken);
                continue;
            }

            return response;
        }

        throw new InvalidOperationException("The Agent GET retry loop ended without a response.");
    }

    private static async Task<HttpResponseMessage> SendAgentRequestAsync<T>(
        HttpClient client,
        AgentCredentials credentials,
        string path,
        T payload,
        CancellationToken cancellationToken)
    {
        for (var attempt = 0; attempt < 2; attempt++)
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, path)
            {
                Content = JsonContent.Create(payload)
            };
            request.Headers.Add("X-Print-Agent-Id", credentials.AgentDeviceId.ToString());
            request.Headers.Add("X-Print-Agent-Secret", credentials.AgentSecret);
            var response = await client.SendAsync(request, cancellationToken);
            var retryDelay = GetRateLimitRetryDelay(response);
            if (attempt == 0 && retryDelay is TimeSpan delay)
            {
                // Rate limiting is checked in the authenticated Agent endpoint
                // filter before the handler executes, so this POST was not applied.
                response.Dispose();
                await Task.Delay(delay, cancellationToken);
                continue;
            }

            return response;
        }

        throw new InvalidOperationException("The Agent POST retry loop ended without a response.");
    }

    private static TimeSpan? GetRateLimitRetryDelay(HttpResponseMessage response)
    {
        if (response.StatusCode != HttpStatusCode.TooManyRequests)
            return null;

        var retryAfter = response.Headers.RetryAfter;
        var delay = retryAfter?.Delta ??
            (retryAfter?.Date is DateTimeOffset retryAt
                ? retryAt - DateTimeOffset.UtcNow
                : TimeSpan.FromSeconds(1));
        delay = TimeSpan.FromMilliseconds(Math.Clamp(delay.TotalMilliseconds, 250, 60_000));
        return delay + TimeSpan.FromMilliseconds(Random.Shared.Next(50, 200));
    }
}
