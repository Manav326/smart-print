import { useCallback, useEffect, useState, type FormEvent } from "react";
import { ArrowLeft, ArrowRight, Eye, EyeOff, LockKeyhole, Mail, Printer, ShieldCheck, Sparkles, Store, UserRound } from "lucide-react";
import { confirmEmail, isPlatformAdminSession, registerShop, requestPasswordReset, resetPassword, signIn, storeTokens, type AuthTokens } from "./api";
import { isDesktopApp } from "./desktop-bridge";
import ThemeToggleButton from "./ThemeToggleButton";
import BrandLockup from "./BrandLockup";
import ShopGoogleSignInButton from "./ShopGoogleSignInButton";
import { LanguageSwitcher, useLocale, translateUi, translateUiText } from "./i18n";

export default function AuthScreen({ onAuthenticated, dark, onToggleTheme }: { onAuthenticated: (tokens: AuthTokens) => void; dark: boolean; onToggleTheme: () => void }) {
  const { locale } = useLocale();
  const t = (value: string) => translateUiText(locale, value);
  const desktop = isDesktopApp();
  const searchParams = new URLSearchParams(window.location.search);
  const queryMode = searchParams.get("mode");
  const resetTokenFromUrl = searchParams.get("token")?.trim() ?? "";
  const resetEmailFromUrl = searchParams.get("email")?.trim() ?? "";
  const initialMode = window.location.pathname.replace(/\/+$/, "") === "/signup" || queryMode === "register"
    ? "register"
    : queryMode === "reset" && resetTokenFromUrl
      ? "reset"
      : queryMode === "forgot"
        ? "forgot"
        : "signin";
  const [mode, setMode] = useState<"signin" | "register" | "forgot" | "reset">(initialMode);
  const [showPassword, setShowPassword] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [businessName, setBusinessName] = useState("");
  const [ownerName, setOwnerName] = useState("");
  const [email, setEmail] = useState(resetEmailFromUrl);
  const [password, setPassword] = useState("");
  const [resetToken, setResetToken] = useState(resetTokenFromUrl);

  useEffect(() => {
    if (queryMode !== "confirm-email" || !resetEmailFromUrl || !resetTokenFromUrl) return;
    let active = true;
    setBusy(true);
    setError("");
    void confirmEmail(resetEmailFromUrl, resetTokenFromUrl)
      .then(result => {
        if (!active) return;
        setNotice(t(result.message));
      })
      .catch(exception => {
        if (!active) return;
        setError(exception instanceof Error ? t(exception.message) : t("This email confirmation link is invalid or has expired."));
      })
      .finally(() => {
        if (active) setBusy(false);
      });
    return () => { active = false; };
  }, [queryMode, resetEmailFromUrl, resetTokenFromUrl]);

  const authenticateWithGoogle = useCallback(async (tokens: AuthTokens) => {
    if (isPlatformAdminSession(tokens)) {
      throw new Error("Platform administrator accounts must sign in at /admin.");
    }
    await storeTokens(tokens, "shop");
    onAuthenticated(tokens);
  }, [onAuthenticated]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError("");
    setNotice("");

    if (mode === "forgot") {
      setBusy(true);
      try {
        const result = await requestPasswordReset(email.trim(), "shop");
        setNotice(result.emailConfigured
          ? t("If an account exists for that email address, password reset instructions have been sent.")
          : t("Password reset email delivery is not configured on this server. Contact SmartPrint support for assistance."));
      } catch (exception) {
        setError(exception instanceof Error ? t(exception.message) : t("Something went wrong. Please try again."));
      } finally {
        setBusy(false);
      }
      return;
    }

    if (mode === "reset") {
      if (password.length < 12) {
        setError(t("Use at least 12 characters for your password."));
        return;
      }
      setBusy(true);
      try {
        await resetPassword(email.trim(), resetToken.trim(), password);
        setPassword("");
        setResetToken("");
        setMode("signin");
        setNotice(t("Your password has been updated. Sign in with your new password."));
      } catch (exception) {
        setError(exception instanceof Error ? t(exception.message) : t("Something went wrong. Please try again."));
      } finally {
        setBusy(false);
      }
      return;
    }

    if (mode === "register" && password.length < 12) {
      setError(t("Use at least 12 characters for your password."));
      return;
    }

    setBusy(true);
    try {
      const tokens = mode === "register"
        ? await registerShop({ businessName, ownerName, email, password })
        : await signIn(email, password);
      if (isPlatformAdminSession(tokens)) {
        throw new Error("Platform administrator accounts must sign in at /admin.");
      }
      // On desktop, persist the shop session in Windows Credential Manager
      // before entering the workspace. Web shop credentials have their own key.
      await storeTokens(tokens, "shop");
      onAuthenticated(tokens);
    } catch (exception) {
      setError(exception instanceof Error ? t(exception.message) : t("Something went wrong. Please try again."));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="auth-screen">
      <div className="auth-glow auth-glow-one"/><div className="auth-glow auth-glow-two"/>
      <header className="auth-topbar">
        <BrandLockup className="auth-brand" />
        <div className="auth-top-actions"><ThemeToggleButton dark={dark} onToggle={onToggleTheme}/><LanguageSwitcher compact/>{!desktop && <a className="auth-home-link" href="/"><ArrowLeft size={14}/> {translateUi(locale,"auth.backToWebsite")}</a>}<span className="auth-top-note"><ShieldCheck size={15}/> {translateUi(locale,"auth.secureWorkspace")}</span></div>
      </header>
      <main className="auth-layout">
        <section className="auth-story">
          <div className="auth-kicker"><Sparkles size={14}/> {t("Printing, reimagined")}</div>
          <h1>{t("Your print shop.")}<br/><span>{t("In perfect flow.")}</span></h1>
          <p>{t("One beautifully simple workspace to manage printers, connect customers and keep every job moving.")}</p>
          <div className="auth-benefits">
            <div><span><QrCodeIcon/></span><div><strong>{t("One scan to start")}</strong><small>{t("Let customers connect through a secure QR station.")}</small></div></div>
            <div><span><Printer size={17}/></span><div><strong>{t("Your printers, together")}</strong><small>{t("Bring different printer brands into one workspace.")}</small></div></div>
            <div><span><LockKeyhole size={17}/></span><div><strong>{t("Your shop stays yours")}</strong><small>{t("Private data and settings, isolated to your shop.")}</small></div></div>
          </div>
          <div className="auth-proof"><span className="proof-line"/><span>{t("BUILT FOR INDEPENDENT PRINT SHOPS")}</span></div>
        </section>
        <section className="auth-card">
          <div className="auth-card-heading"><div className="auth-card-icon"><Store size={20}/></div><div><span>{t("WELCOME TO SMART PRINT")}</span><h2>{mode === "forgot" ? t("Reset your password") : mode === "reset" ? t("Choose a new password") : translateUi(locale, mode === "signin" ? "auth.welcomeBack" : "auth.setupShop")}</h2><p>{mode === "forgot" ? t("Enter your shop email address to receive a password reset link.") : mode === "reset" ? t("Enter a strong new password of at least 12 characters.") : translateUi(locale, mode === "signin" ? "auth.signInHint" : "auth.createShopHint")}</p></div></div>
          <div className="auth-tabs"><button className={mode === "signin" || mode === "forgot" || mode === "reset" ? "selected" : ""} onClick={() => {setMode("signin");setError("");setNotice("");}}>{translateUi(locale,"auth.signIn")}</button><button className={mode === "register" ? "selected" : ""} onClick={() => {setMode("register");setError("");setNotice("");}}>{translateUi(locale,"auth.createAccount")}</button></div>
          <form className="auth-form" onSubmit={submit}>
            {mode === "register" && <>
              <label>{translateUi(locale,"auth.businessName")}<div className="auth-input"><Store size={16}/><input value={businessName} onChange={e=>setBusinessName(e.target.value)} placeholder={translateUi(locale,"auth.shopNamePlaceholder")} required maxLength={180}/></div></label>
              <label>{translateUi(locale,"auth.shopOwnerName")}<div className="auth-input"><UserRound size={16}/><input value={ownerName} onChange={e=>setOwnerName(e.target.value)} placeholder={translateUi(locale,"auth.shopOwnerName")} required maxLength={160}/></div></label>
            </>}
            <label>{translateUi(locale,"auth.email")}<div className="auth-input"><Mail size={16}/><input type="email" autoComplete="email" value={email} onChange={e=>setEmail(e.target.value)} placeholder={translateUi(locale,"auth.emailPlaceholder")} required maxLength={256}/></div></label>
            {mode !== "forgot" && (
              <label>{mode === "reset" ? t("New password") : translateUi(locale,"auth.password")}<div className="auth-input"><LockKeyhole size={16}/><input type={showPassword ? "text" : "password"} autoComplete={mode === "signin" ? "current-password" : "new-password"} value={password} onChange={e=>setPassword(e.target.value)} placeholder={mode === "signin" ? translateUi(locale,"auth.passwordPlaceholder") : t("At least 12 characters")} required minLength={mode === "register" || mode === "reset" ? 12 : 1}/><button type="button" className="password-eye" aria-label={showPassword ? t("Hide password") : t("Show password")} onClick={()=>setShowPassword(!showPassword)}>{showPassword ? <EyeOff size={16}/> : <Eye size={16}/>}</button></div></label>
            )}
            {mode === "signin" && (
              <div className="auth-forgot-row">
                <button type="button" className="auth-forgot-link" onClick={() => { setMode("forgot"); setError(""); setNotice(""); }}>
                  {translateUi(locale, "auth.forgotPassword")}
                </button>
              </div>
            )}
            {(mode === "forgot" || mode === "reset") && (
              <div className="auth-forgot-row">
                <button type="button" className="auth-forgot-link" onClick={() => { setMode("signin"); setError(""); setNotice(""); }}>
                  {t("Back to sign in")}
                </button>
              </div>
            )}
            {error && <div className="auth-error" role="alert">{error}</div>}
            {notice && <div className="auth-success" role="status">{notice}</div>}
            <button className="auth-submit" type="submit" disabled={busy}>{busy ? <span className="button-spinner"/> : <>{mode === "forgot" ? t("Send reset link") : mode === "reset" ? t("Update password") : translateUi(locale,mode === "signin" ? "auth.signIn" : "auth.createAccount")}<ArrowRight size={16}/></>}</button>
          </form>
          {mode === "signin" && <ShopGoogleSignInButton onAuthenticated={authenticateWithGoogle} />}
          {mode === "register" ? <div className="trial-note"><ShieldCheck size={15}/> {translateUi(locale,"auth.trialNote")}</div> : <div className="auth-secure-note"><LockKeyhole size={13}/> {t("Your connection is protected with encrypted authentication.")}</div>}
          <div className="auth-card-footer">
            {t("By continuing, you agree to the")}{" "}
            <a href="/terms-of-service/" target="_blank" rel="noreferrer">{t("Terms of service")}</a>{" "}
            {t("and")}{" "}
            <a href="/privacy-policy/" target="_blank" rel="noreferrer">{t("Privacy policy")}</a>.
          </div>
        </section>
      </main>
      <footer className="auth-footer"><span>© 2026 SmartPrint by QuantaEdge</span><span>smartprint.quantaedge.in</span><span>{t("Thoughtfully made for print shops.")}</span></footer>
    </div>
  );
}

function QrCodeIcon() {
  return <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><path d="M14 14h3v3h-3zM20 14v2M14 20h2M20 19v2M18 17h3"/></svg>;
}
