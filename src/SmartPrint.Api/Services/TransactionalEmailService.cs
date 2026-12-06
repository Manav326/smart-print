using System.Diagnostics.CodeAnalysis;
using MailKit;
using MailKit.Net.Smtp;
using MailKit.Security;
using MimeKit;

namespace SmartPrint.Api.Services;

public sealed class TransactionalEmailService(
    IConfiguration configuration,
    ILogger<TransactionalEmailService> logger)
{
    private string Host => configuration["Smtp:Host"]?.Trim() ?? string.Empty;
    private int Port => Math.Clamp(configuration.GetValue<int?>("Smtp:Port") ?? 587, 1, 65535);
    private bool EnableSsl => configuration.GetValue<bool?>("Smtp:EnableSsl") ?? true;
    private string Username => configuration["Smtp:Username"]?.Trim() ?? string.Empty;
    private string Password => configuration["Smtp:Password"] ?? string.Empty;
    private string FromAddress => configuration["Smtp:FromAddress"]?.Trim() ?? string.Empty;
    private string FromName => configuration["Smtp:FromName"]?.Trim() is { Length: > 0 } name
        ? name
        : "SmartPrint by QuantaEdge";

    public bool IsConfigured =>
        !string.IsNullOrWhiteSpace(Host) &&
        TryParseEmailAddress(FromAddress, out _);

    internal static bool TryParseEmailAddress(string? value, [NotNullWhen(true)] out MailboxAddress? parsed)
    {
        parsed = null;
        if (string.IsNullOrWhiteSpace(value))
        {
            return false;
        }

        var trimmed = value.Trim();
        if (!MailboxAddress.TryParse(trimmed, out var candidate) ||
            candidate is null ||
            string.IsNullOrWhiteSpace(candidate.Address))
        {
            return false;
        }

        var atIndex = candidate.Address.IndexOf('@');
        if (atIndex <= 0 ||
            atIndex >= candidate.Address.Length - 1 ||
            !System.Net.Mail.MailAddress.TryCreate(candidate.Address, out var mailAddress) ||
            string.IsNullOrWhiteSpace(mailAddress.Host))
        {
            return false;
        }

        parsed = candidate;
        return true;
    }

    public async Task<bool> TrySendPasswordResetAsync(
        string recipientEmail,
        string recipientName,
        string resetUrl,
        CancellationToken cancellationToken)
    {
        if (!IsConfigured)
        {
            logger.LogWarning("Password reset requested, but Smtp:Host / Smtp:FromAddress is not configured.");
            return false;
        }

        var subject = "Reset your SmartPrint password";
        var body =
            $"Hello {recipientName},\n\n" +
            "We received a request to reset the password for your SmartPrint account.\n\n" +
            $"Reset your password using this link:\n{resetUrl}\n\n" +
            "If you did not request a password reset, you can safely ignore this email. Your existing password remains unchanged.\n\n" +
            "— SmartPrint by QuantaEdge";

        return await SendPlainTextAsync(recipientEmail, recipientName, subject, body, cancellationToken);
    }

    public async Task<bool> TrySendEmailConfirmationAsync(
        string recipientEmail,
        string recipientName,
        string confirmationUrl,
        CancellationToken cancellationToken)
    {
        if (!IsConfigured)
        {
            logger.LogInformation("Email confirmation skipped because Smtp:Host / Smtp:FromAddress is not configured.");
            return false;
        }

        var subject = "Verify your SmartPrint email address";
        var body =
            $"Hello {recipientName},\n\n" +
            "Please confirm your email address to finish securing your SmartPrint account:\n\n" +
            $"{confirmationUrl}\n\n" +
            "If you did not create a SmartPrint account, you can ignore this email.\n\n" +
            "— SmartPrint by QuantaEdge";

        return await SendPlainTextAsync(recipientEmail, recipientName, subject, body, cancellationToken);
    }

    private async Task<bool> SendPlainTextAsync(
        string recipientEmail,
        string recipientName,
        string subject,
        string textBody,
        CancellationToken cancellationToken)
    {
        if (!TryParseEmailAddress(FromAddress, out var sender) ||
            !TryParseEmailAddress(recipientEmail, out var recipient))
        {
            return false;
        }

        var message = new MimeMessage();
        message.From.Add(new MailboxAddress(FromName, sender.Address));
        message.To.Add(new MailboxAddress(string.IsNullOrWhiteSpace(recipientName) ? recipient.Address : recipientName, recipient.Address));
        message.Subject = subject;
        message.Body = new TextPart("plain") { Text = textBody };

        using var client = new SmtpClient
        {
            Timeout = 15_000
        };

        try
        {
            var socketOptions = !EnableSsl
                ? SecureSocketOptions.None
                : Port == 465
                    ? SecureSocketOptions.SslOnConnect
                    : SecureSocketOptions.StartTls;
            await client.ConnectAsync(Host, Port, socketOptions, cancellationToken);
            if (!string.IsNullOrWhiteSpace(Username))
            {
                await client.AuthenticateAsync(Username, Password, cancellationToken);
            }

            await client.SendAsync(message, cancellationToken);
            await client.DisconnectAsync(true, cancellationToken);
            return true;
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception exception)
        {
            logger.LogWarning(exception, "Could not deliver transactional email via SMTP.");
            return false;
        }
    }
}
