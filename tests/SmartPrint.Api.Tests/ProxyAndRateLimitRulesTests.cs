using System.Net;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.HttpOverrides;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using SmartPrint.Api.Security;

namespace SmartPrint.Api.Tests;

public sealed class ProxyAndRateLimitRulesTests
{
    [Fact]
    public void ConfigureForwardedHeadersTrustsPrivateReverseProxySubnets()
    {
        var options = new ForwardedHeadersOptions();
        ProxyAndRateLimitRules.ConfigureForwardedHeaders(options);

        Assert.Equal(ForwardedHeaders.XForwardedFor | ForwardedHeaders.XForwardedProto, options.ForwardedHeaders);
        Assert.Equal(2, options.ForwardLimit);
        Assert.Contains(options.KnownIPNetworks, network => network.Contains(IPAddress.Parse("172.18.0.5")));
        Assert.Contains(options.KnownIPNetworks, network => network.Contains(IPAddress.Parse("10.1.2.3")));
        Assert.Contains(options.KnownIPNetworks, network => network.Contains(IPAddress.Parse("192.168.1.20")));
        Assert.DoesNotContain(options.KnownIPNetworks, network => network.Contains(IPAddress.Parse("203.0.113.50")));
    }

    [Fact]
    public async Task ForwardedHeadersMiddlewareAppliesClientIpFromDockerProxyAndRejectsPublicSpoofing()
    {
        var options = new ForwardedHeadersOptions();
        ProxyAndRateLimitRules.ConfigureForwardedHeaders(options);
        var middleware = new ForwardedHeadersMiddleware(
            _ => Task.CompletedTask,
            NullLoggerFactory.Instance,
            Options.Create(options));

        var proxiedContext = new DefaultHttpContext();
        proxiedContext.Connection.RemoteIpAddress = IPAddress.Parse("172.18.0.10");
        proxiedContext.Request.Headers["X-Forwarded-For"] = "198.51.100.42";
        proxiedContext.Request.Headers["X-Forwarded-Proto"] = "https";
        await middleware.Invoke(proxiedContext);

        Assert.Equal("198.51.100.42", ProxyAndRateLimitRules.GetClientIpPartitionKey(proxiedContext));
        Assert.Equal("https", proxiedContext.Request.Scheme);

        var untrustedContext = new DefaultHttpContext();
        untrustedContext.Connection.RemoteIpAddress = IPAddress.Parse("203.0.113.50");
        untrustedContext.Request.Headers["X-Forwarded-For"] = "198.51.100.99";
        await middleware.Invoke(untrustedContext);

        Assert.Equal("203.0.113.50", ProxyAndRateLimitRules.GetClientIpPartitionKey(untrustedContext));
    }

    [Fact]
    public void SessionRateLimitPartitionKeyIsolatesSessionsAndHashesTokens()
    {
        var first = new DefaultHttpContext();
        first.Connection.RemoteIpAddress = IPAddress.Parse("198.51.100.10");
        first.Request.Headers["X-Print-Session"] = "secret-session-token-alpha";

        var second = new DefaultHttpContext();
        second.Connection.RemoteIpAddress = IPAddress.Parse("198.51.100.10");
        second.Request.Headers["X-Print-Session"] = "secret-session-token-beta";

        var anonymous = new DefaultHttpContext();
        anonymous.Connection.RemoteIpAddress = IPAddress.Parse("198.51.100.10");

        var firstKey = ProxyAndRateLimitRules.GetSessionOrIpPartitionKey(first);
        var secondKey = ProxyAndRateLimitRules.GetSessionOrIpPartitionKey(second);
        var anonymousKey = ProxyAndRateLimitRules.GetSessionOrIpPartitionKey(anonymous);

        Assert.StartsWith("session:", firstKey);
        Assert.DoesNotContain("secret-session-token-alpha", firstKey);
        Assert.NotEqual(firstKey, secondKey);
        Assert.Equal("ip:198.51.100.10", anonymousKey);
    }
}
