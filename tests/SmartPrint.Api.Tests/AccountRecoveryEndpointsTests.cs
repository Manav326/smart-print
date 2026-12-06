using System.Security.Claims;
using Microsoft.Extensions.Configuration;
using SmartPrint.Api.Domain;
using SmartPrint.Api.Endpoints;
using SmartPrint.Api.Security;

namespace SmartPrint.Api.Tests;

public sealed class AccountRecoveryEndpointsTests
{
    [Fact]
    public void PublicRecoveryAllowsOnlyMatchingShopOrCustomerAccountsAndBlocksPlatformAdmins()
    {
        var tenantId = Guid.NewGuid();
        var shopOwner = new AppUser { Id = Guid.NewGuid(), TenantId = tenantId, Email = "shop@example.com" };
        var customer = new AppUser { Id = Guid.NewGuid(), TenantId = null, Email = "customer@example.com" };
        var platformAdmin = new AppUser { Id = Guid.NewGuid(), TenantId = null, Email = "admin@example.com" };

        var shopClaims = new[] { new Claim("shop_role", "ShopOwner") };
        var customerClaims = new[] { new Claim(CustomerIdentity.RoleClaim, CustomerIdentity.RoleValue) };
        var adminClaims = new[] { new Claim(PlatformAdminAuthorization.ClaimType, PlatformAdminAuthorization.ClaimValue) };

        Assert.True(AccountRecoveryRules.CanServePublicRecovery("shop", shopOwner, shopClaims));
        Assert.False(AccountRecoveryRules.CanServePublicRecovery("customer", shopOwner, shopClaims));

        Assert.True(AccountRecoveryRules.CanServePublicRecovery("customer", customer, customerClaims));
        Assert.False(AccountRecoveryRules.CanServePublicRecovery("shop", customer, customerClaims));

        Assert.False(AccountRecoveryRules.CanServePublicRecovery("shop", platformAdmin, adminClaims));
        Assert.False(AccountRecoveryRules.CanServePublicRecovery("customer", platformAdmin, adminClaims));
        Assert.False(AccountRecoveryRules.CanServePublicRecovery("admin", platformAdmin, adminClaims));
    }

    [Fact]
    public void ResolvePublicOriginPrefersConfiguredPortalOriginAndTrimsTrailingSlash()
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["PublicPortal:BaseUrl"] = "https://smartprint.quantaedge.in/"
            })
            .Build();

        Assert.Equal(
            "https://smartprint.quantaedge.in",
            AccountRecoveryEndpoints.ResolvePublicOrigin(configuration, null));
    }
}
