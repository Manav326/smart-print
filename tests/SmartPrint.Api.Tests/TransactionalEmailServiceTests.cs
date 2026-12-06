using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging.Abstractions;
using SmartPrint.Api.Services;

namespace SmartPrint.Api.Tests;

public sealed class TransactionalEmailServiceTests
{
    [Fact]
    public async Task UnconfiguredSmtpReportsNotConfiguredAndSkipsSendGracefully()
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>())
            .Build();
        var service = new TransactionalEmailService(
            configuration,
            NullLogger<TransactionalEmailService>.Instance);

        Assert.False(service.IsConfigured);
        Assert.False(await service.TrySendPasswordResetAsync(
            "owner@example.com",
            "Shop Owner",
            "https://smartprint.quantaedge.in/shop?mode=reset",
            CancellationToken.None));
        Assert.False(await service.TrySendEmailConfirmationAsync(
            "owner@example.com",
            "Shop Owner",
            "https://smartprint.quantaedge.in/shop?mode=confirm",
            CancellationToken.None));
    }

    [Fact]
    public void ConfiguredHostAndValidSenderAddressMarksServiceConfigured()
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["Smtp:Host"] = "smtp.example.com",
                ["Smtp:Port"] = "587",
                ["Smtp:FromAddress"] = "support@quantaedge.in",
                ["Smtp:FromName"] = "SmartPrint Support"
            })
            .Build();
        var service = new TransactionalEmailService(
            configuration,
            NullLogger<TransactionalEmailService>.Instance);

        Assert.True(service.IsConfigured);
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("not-an-email")]
    [InlineData("@quantaedge.in")]
    [InlineData("support@")]
    public void InvalidFromAddressLeavesServiceUnconfigured(string fromAddress)
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["Smtp:Host"] = "smtp.example.com",
                ["Smtp:FromAddress"] = fromAddress
            })
            .Build();
        var service = new TransactionalEmailService(
            configuration,
            NullLogger<TransactionalEmailService>.Instance);

        Assert.False(service.IsConfigured);
    }
}
