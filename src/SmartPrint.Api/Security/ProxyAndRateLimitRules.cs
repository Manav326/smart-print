using System.Net;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.HttpOverrides;

namespace SmartPrint.Api.Security;

/// <summary>
/// Centralizes reverse-proxy forwarded-header trust and rate-limit partition keys
/// so public visitors behind Nginx/Cloudflare are isolated per client IP and per
/// customer print session rather than sharing the reverse proxy's container IP.
/// </summary>
public static class ProxyAndRateLimitRules
{
    public static void ConfigureForwardedHeaders(ForwardedHeadersOptions options)
    {
        ArgumentNullException.ThrowIfNull(options);
        options.ForwardedHeaders = ForwardedHeaders.XForwardedFor | ForwardedHeaders.XForwardedProto;
        options.ForwardLimit = 2;

        // Trust Docker bridge and private reverse-proxy subnets (e.g. the portal Nginx container)
        // in addition to ASP.NET Core's default loopback proxies, without opening arbitrary public headers.
        AddKnownNetworkIfMissing(options, new System.Net.IPNetwork(IPAddress.Parse("10.0.0.0"), 8));
        AddKnownNetworkIfMissing(options, new System.Net.IPNetwork(IPAddress.Parse("172.16.0.0"), 12));
        AddKnownNetworkIfMissing(options, new System.Net.IPNetwork(IPAddress.Parse("192.168.0.0"), 16));
        AddKnownNetworkIfMissing(options, new System.Net.IPNetwork(IPAddress.Parse("fc00::"), 7));
    }

    public static string GetClientIpPartitionKey(HttpContext context)
    {
        ArgumentNullException.ThrowIfNull(context);
        return context.Connection.RemoteIpAddress?.ToString() ?? "unknown";
    }

    public static string GetSessionOrIpPartitionKey(HttpContext context)
    {
        ArgumentNullException.ThrowIfNull(context);
        var sessionToken = context.Request.Headers["X-Print-Session"].FirstOrDefault();
        if (!string.IsNullOrWhiteSpace(sessionToken))
        {
            var hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(sessionToken.Trim())))
                .ToLowerInvariant();
            return $"session:{hash}";
        }

        return $"ip:{GetClientIpPartitionKey(context)}";
    }

    private static void AddKnownNetworkIfMissing(ForwardedHeadersOptions options, System.Net.IPNetwork network)
    {
        if (!options.KnownIPNetworks.Contains(network))
        {
            options.KnownIPNetworks.Add(network);
        }
    }
}
