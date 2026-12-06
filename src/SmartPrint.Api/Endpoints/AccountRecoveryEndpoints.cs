using System.Net.Mail;
using System.Text;
using Microsoft.AspNetCore.Identity;
using Microsoft.AspNetCore.WebUtilities;
using Microsoft.EntityFrameworkCore;
using SmartPrint.Api.Data;
using SmartPrint.Api.Domain;
using SmartPrint.Api.Security;
using SmartPrint.Api.Services;

namespace SmartPrint.Api.Endpoints;

public static class AccountRecoveryEndpoints
{
    public static RouteGroupBuilder MapAccountRecoveryEndpoints(this RouteGroupBuilder auth)
    {
        auth.MapPost("/forgot-password", async (
            ForgotPasswordRequest request,
            UserManager<AppUser> userManager,
            TransactionalEmailService emailService,
            IConfiguration configuration,
            HttpContext httpContext,
            CancellationToken ct) =>
        {
            httpContext.Response.Headers.CacheControl = "no-store";
            var email = request.Email?.Trim() ?? string.Empty;
            var surface = string.IsNullOrWhiteSpace(request.Surface) ? "shop" : request.Surface.Trim().ToLowerInvariant();

            if (string.IsNullOrWhiteSpace(email) || email.Length > 256 || !MailAddress.TryCreate(email, out _) ||
                surface is not ("shop" or "customer"))
            {
                return Results.ValidationProblem(new Dictionary<string, string[]>
                {
                    ["email"] = ["Enter a valid email address."]
                });
            }

            if (emailService.IsConfigured)
            {
                var user = await userManager.FindByEmailAsync(email);
                if (user is not null)
                {
                    var claims = await userManager.GetClaimsAsync(user);
                    if (AccountRecoveryRules.CanServePublicRecovery(surface, user, claims))
                    {
                        var rawToken = await userManager.GeneratePasswordResetTokenAsync(user);
                        var encodedToken = WebEncoders.Base64UrlEncode(Encoding.UTF8.GetBytes(rawToken));
                        var origin = ResolvePublicOrigin(configuration, httpContext);
                        var targetPath = surface == "shop" ? "/shop" : "/account-deletion/";
                        var resetUrl = $"{origin}{targetPath}?mode=reset&email={Uri.EscapeDataString(user.Email ?? email)}&token={Uri.EscapeDataString(encodedToken)}";
                        await emailService.TrySendPasswordResetAsync(
                            user.Email ?? email,
                            user.DisplayName,
                            resetUrl,
                            ct);
                    }
                }
            }

            return Results.Ok(new
            {
                accepted = true,
                emailConfigured = emailService.IsConfigured,
                message = "If an account exists for that email address, password reset instructions have been sent."
            });
        }).AllowAnonymous();

        auth.MapPost("/reset-password", async (
            ResetPasswordRequest request,
            UserManager<AppUser> userManager,
            SmartPrintDbContext db,
            HttpContext httpContext,
            CancellationToken ct) =>
        {
            httpContext.Response.Headers.CacheControl = "no-store";
            var email = request.Email?.Trim() ?? string.Empty;
            if (string.IsNullOrWhiteSpace(email) || email.Length > 256 || !MailAddress.TryCreate(email, out _) ||
                string.IsNullOrWhiteSpace(request.Token) || string.IsNullOrEmpty(request.NewPassword))
            {
                return Results.BadRequest(new
                {
                    code = "invalid_password_reset_request",
                    message = "A valid email address, reset token and new password are required."
                });
            }

            string decodedToken;
            try
            {
                decodedToken = Encoding.UTF8.GetString(WebEncoders.Base64UrlDecode(request.Token.Trim()));
            }
            catch (FormatException)
            {
                return Results.BadRequest(new
                {
                    code = "invalid_password_reset_token",
                    message = "This password reset link is invalid or has expired. Request a new reset email."
                });
            }

            var user = await userManager.FindByEmailAsync(email);
            if (user is null)
            {
                return Results.BadRequest(new
                {
                    code = "invalid_password_reset_token",
                    message = "This password reset link is invalid or has expired. Request a new reset email."
                });
            }

            var claims = await userManager.GetClaimsAsync(user);
            if (PlatformAdminAuthorization.IsPlatformAdmin(user.TenantId, claims))
            {
                return Results.BadRequest(new
                {
                    code = "invalid_password_reset_token",
                    message = "This password reset link is invalid or has expired. Request a new reset email."
                });
            }

            await using var transaction = await db.Database.BeginTransactionAsync(ct);
            var resetResult = await userManager.ResetPasswordAsync(user, decodedToken, request.NewPassword);
            if (!resetResult.Succeeded)
            {
                await transaction.RollbackAsync(ct);
                var passwordErrors = resetResult.Errors
                    .Where(error => !error.Code.Contains("Token", StringComparison.OrdinalIgnoreCase))
                    .ToArray();
                if (passwordErrors.Length > 0 && passwordErrors.Length == resetResult.Errors.Count())
                {
                    return Results.ValidationProblem(passwordErrors
                        .GroupBy(error => error.Code)
                        .ToDictionary(group => group.Key, group => group.Select(error => error.Description).ToArray()));
                }

                return Results.BadRequest(new
                {
                    code = "invalid_password_reset_token",
                    message = "This password reset link is invalid or has expired. Request a new reset email."
                });
            }

            var now = DateTimeOffset.UtcNow;
            await db.RefreshTokens
                .Where(token => token.UserId == user.Id && token.RevokedUtc == null)
                .ExecuteUpdateAsync(update => update.SetProperty(token => token.RevokedUtc, now), ct);
            await transaction.CommitAsync(ct);

            return Results.Ok(new
            {
                reset = true,
                message = "Your password has been updated. Sign in with your new password."
            });
        }).AllowAnonymous();

        auth.MapPost("/confirm-email", async (
            ConfirmEmailRequest request,
            UserManager<AppUser> userManager,
            HttpContext httpContext) =>
        {
            httpContext.Response.Headers.CacheControl = "no-store";
            var email = request.Email?.Trim() ?? string.Empty;
            if (string.IsNullOrWhiteSpace(email) || email.Length > 256 || !MailAddress.TryCreate(email, out _) ||
                string.IsNullOrWhiteSpace(request.Token))
            {
                return Results.BadRequest(new
                {
                    code = "invalid_email_confirmation_request",
                    message = "A valid email address and confirmation token are required."
                });
            }

            string decodedToken;
            try
            {
                decodedToken = Encoding.UTF8.GetString(WebEncoders.Base64UrlDecode(request.Token.Trim()));
            }
            catch (FormatException)
            {
                return Results.BadRequest(new
                {
                    code = "invalid_email_confirmation_token",
                    message = "This email confirmation link is invalid or has expired."
                });
            }

            var user = await userManager.FindByEmailAsync(email);
            if (user is null)
            {
                return Results.BadRequest(new
                {
                    code = "invalid_email_confirmation_token",
                    message = "This email confirmation link is invalid or has expired."
                });
            }

            if (user.EmailConfirmed)
            {
                return Results.Ok(new { confirmed = true, message = "Your email address is already verified." });
            }

            var result = await userManager.ConfirmEmailAsync(user, decodedToken);
            if (!result.Succeeded)
            {
                return Results.BadRequest(new
                {
                    code = "invalid_email_confirmation_token",
                    message = "This email confirmation link is invalid or has expired."
                });
            }

            return Results.Ok(new { confirmed = true, message = "Your email address has been verified." });
        }).AllowAnonymous();

        auth.MapPost("/resend-confirmation", async (
            ForgotPasswordRequest request,
            UserManager<AppUser> userManager,
            TransactionalEmailService emailService,
            IConfiguration configuration,
            HttpContext httpContext,
            CancellationToken ct) =>
        {
            httpContext.Response.Headers.CacheControl = "no-store";
            var email = request.Email?.Trim() ?? string.Empty;
            var surface = string.IsNullOrWhiteSpace(request.Surface) ? "shop" : request.Surface.Trim().ToLowerInvariant();
            if (string.IsNullOrWhiteSpace(email) || email.Length > 256 || !MailAddress.TryCreate(email, out _) ||
                surface is not ("shop" or "customer"))
            {
                return Results.ValidationProblem(new Dictionary<string, string[]>
                {
                    ["email"] = ["Enter a valid email address."]
                });
            }

            if (emailService.IsConfigured)
            {
                var user = await userManager.FindByEmailAsync(email);
                if (user is not null && !user.EmailConfirmed)
                {
                    var claims = await userManager.GetClaimsAsync(user);
                    if (AccountRecoveryRules.CanServePublicRecovery(surface, user, claims))
                    {
                        await TrySendConfirmationEmailAsync(
                            user, surface, userManager, emailService, configuration, httpContext, ct);
                    }
                }
            }

            return Results.Ok(new
            {
                accepted = true,
                emailConfigured = emailService.IsConfigured,
                message = "If an unverified account exists for that email address, a verification email has been sent."
            });
        }).AllowAnonymous();

        return auth;
    }

    public static async Task TrySendConfirmationEmailAsync(
        AppUser user,
        string surface,
        UserManager<AppUser> userManager,
        TransactionalEmailService emailService,
        IConfiguration configuration,
        HttpContext? httpContext,
        CancellationToken ct)
    {
        if (!emailService.IsConfigured || user.EmailConfirmed || string.IsNullOrWhiteSpace(user.Email))
        {
            return;
        }

        var rawToken = await userManager.GenerateEmailConfirmationTokenAsync(user);
        var encodedToken = WebEncoders.Base64UrlEncode(Encoding.UTF8.GetBytes(rawToken));
        var origin = ResolvePublicOrigin(configuration, httpContext);
        var targetPath = surface == "shop" ? "/shop" : "/account-deletion/";
        var confirmUrl = $"{origin}{targetPath}?mode=confirm-email&email={Uri.EscapeDataString(user.Email)}&token={Uri.EscapeDataString(encodedToken)}";
        await emailService.TrySendEmailConfirmationAsync(user.Email, user.DisplayName, confirmUrl, ct);
    }

    public static string ResolvePublicOrigin(IConfiguration configuration, HttpContext? context)
    {
        var configured = configuration["PublicPortal:BaseUrl"]?.Trim().TrimEnd('/');
        if (!string.IsNullOrWhiteSpace(configured) && Uri.TryCreate(configured, UriKind.Absolute, out var uri))
        {
            return uri.GetLeftPart(UriPartial.Authority).TrimEnd('/');
        }

        if (context is not null)
        {
            return $"{context.Request.Scheme}://{context.Request.Host}".TrimEnd('/');
        }

        return "https://smartprint.quantaedge.in";
    }
}

public static class AccountRecoveryRules
{
    public static bool CanServePublicRecovery(
        string surface,
        AppUser user,
        IEnumerable<System.Security.Claims.Claim> claims)
    {
        ArgumentNullException.ThrowIfNull(user);
        ArgumentNullException.ThrowIfNull(claims);
        var claimList = claims as IReadOnlyCollection<System.Security.Claims.Claim> ?? claims.ToArray();
        var isPlatformAdmin = PlatformAdminAuthorization.IsPlatformAdmin(user.TenantId, claimList);
        if (isPlatformAdmin)
        {
            return false;
        }

        var isCustomer = CustomerIdentity.IsCustomer(user, claimList);
        return surface switch
        {
            "shop" => user.TenantId is not null,
            "customer" => isCustomer,
            _ => false
        };
    }
}

public sealed record ForgotPasswordRequest(string Email, string? Surface = "shop");
public sealed record ResetPasswordRequest(string Email, string Token, string NewPassword);
public sealed record ConfirmEmailRequest(string Email, string Token);
