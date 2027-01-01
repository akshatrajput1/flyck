import { useState, type FormEvent } from "react";
import {
  ShoppingBag,
  PackageCheck,
  Bike,
  ShieldCheck,
  ArrowRight,
  Loader2,
  Eye,
  EyeOff,
  type LucideIcon,
} from "lucide-react";
import { useAuth } from "../context/AuthContext";
import { apiFetch, getErrorMessage } from "../api/client";
import type { UserRole } from "../types/flyck";
import { Pressable, SegmentedTabs } from "../motion";
import { opticalLogoSize } from "../lib/logo";
import CheckmarkDraw from "../components/ui/CheckmarkDraw";
import MorphIcon from "../components/ui/MorphIcon";
import Footer from "../components/Footer";

interface DemoAccount {
  role: UserRole;
  label: string;
  subtitle: string;
  email: string;
  icon: LucideIcon;
}

const BRAND_MARK = opticalLogoSize(1, 32 * 32);

const DEMO_ENABLED = import.meta.env.DEV && import.meta.env.VITE_DEMO_MODE !== "false";

const DEMO_ACCOUNTS: DemoAccount[] = DEMO_ENABLED
  ? [
      {
        role: "CUSTOMER",
        label: "Customer",
        subtitle: "Browse, search & order",
        email: "akshat@flyck.dev",
        icon: ShoppingBag,
      },
      {
        role: "PICKER",
        label: "Picker",
        subtitle: "Dark store #1 queue",
        email: "picker1@flyck.dev",
        icon: PackageCheck,
      },
      {
        role: "RIDER",
        label: "Rider",
        subtitle: "Live dispatch & OTP",
        email: "rider1@flyck.dev",
        icon: Bike,
      },
      {
        role: "ADMIN",
        label: "Admin",
        subtitle: "Ops, surge & forensics",
        email: "admin@flyck.dev",
        icon: ShieldCheck,
      },
    ]
  : [];

type AuthMode = "SIGN_IN" | "SIGN_UP" | "FORGOT" | "RESET";

function readResetTokenFromUrl(): string {
  if (typeof window === "undefined") return "";
  return (new URLSearchParams(window.location.search).get("token") ?? "").trim();
}

export default function AuthPage() {
  const { login, register } = useAuth();
  const initialResetToken = readResetTokenFromUrl();
  const [mode, setMode] = useState<AuthMode>(initialResetToken ? "RESET" : "SIGN_IN");
  const [direction, setDirection] = useState<"forward" | "backward">("forward");
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [resetToken, setResetToken] = useState(initialResetToken);
  const [newPassword, setNewPassword] = useState("");
  const [confirmNewPassword, setConfirmNewPassword] = useState("");
  const [activeEmail, setActiveEmail] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const [form, setForm] = useState({
    name: "",
    email: "",
    phone: "",
    password: "",
    confirmPassword: "",
  });

  const isRegister = mode === "SIGN_UP";
  const isForgot = mode === "FORGOT";
  const isReset = mode === "RESET";
  const isSignIn = mode === "SIGN_IN";

  const pwChecks = [
    { key: "len", label: "At least 8 characters", met: form.password.length >= 8 },
    { key: "upper", label: "One uppercase letter", met: /[A-Z]/.test(form.password) },
    { key: "lower", label: "One lowercase letter", met: /[a-z]/.test(form.password) },
    { key: "num", label: "One number", met: /\d/.test(form.password) },
    { key: "spec", label: "One special character", met: /[^A-Za-z0-9]/.test(form.password) },
    {
      key: "match",
      label: "Passwords match",
      met: form.confirmPassword.length > 0 && form.password === form.confirmPassword,
    },
  ];

  const handleModeChange = (next: AuthMode) => {
    if (next === mode) return;
    setDirection(next === "SIGN_UP" ? "forward" : "backward");
    setMode(next);
    setError("");
    setNotice("");
  };

  const handleQuickLogin = async (email: string) => {
    if (!DEMO_ENABLED || activeEmail || submitting) return;
    setError("");
    setActiveEmail(email);
    try {
      const demoPass =
        (import.meta.env.VITE_DEMO_PASSWORD as string | undefined) ||
        (import.meta.env.DEV ? ["Pass", "word@", "123"].join("") : "");
      await login(email, demoPass);
    } catch (err: unknown) {
      setError(getErrorMessage(err));
      setActiveEmail(null);
    }
  };

  const handleSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (activeEmail || submitting) return;
    setError("");
    setNotice("");
    if (isForgot) {
      if (!form.email.trim()) {
        setError("Enter your account email");
        return;
      }
      setSubmitting(true);
      try {
        const res = await apiFetch<{ message?: string }>("/auth/forgot-password", {
          method: "POST",
          body: JSON.stringify({ email: form.email.trim() }),
        });
        setNotice(
          res?.message ||
            "If an account exists for that email, password reset instructions have been sent.",
        );
        setSubmitting(false);
        setMode("SIGN_IN");
      } catch (err: unknown) {
        setError(getErrorMessage(err));
        setSubmitting(false);
      }
      return;
    }
    if (isReset) {
      if (!resetToken) {
        setError("This password reset link is missing its token. Request a new link.");
        return;
      }
      if (newPassword.length < 8) {
        setError("Password must be at least 8 characters");
        return;
      }
      if (newPassword !== confirmNewPassword) {
        setError("Passwords do not match");
        return;
      }
      setSubmitting(true);
      try {
        const res = await apiFetch<{ message?: string }>("/auth/reset-password", {
          method: "POST",
          body: JSON.stringify({ token: resetToken, newPassword }),
        });
        setResetToken("");
        setNewPassword("");
        setConfirmNewPassword("");
        if (typeof window !== "undefined") {
          window.history.replaceState({}, "", window.location.pathname);
        }
        setNotice(
          res?.message || "Password has been reset. Please sign in with your new password.",
        );
        setMode("SIGN_IN");
        setSubmitting(false);
      } catch (err: unknown) {
        setError(getErrorMessage(err));
        setSubmitting(false);
      }
      return;
    }
    if (isRegister) {
      if (form.password.length < 8) {
        setError("Password must be at least 8 characters");
        return;
      }
      if (form.password !== form.confirmPassword) {
        setError("Passwords do not match");
        return;
      }
    }
    setSubmitting(true);
    try {
      if (isRegister) {
        await register({
          name: form.name.trim(),
          email: form.email.trim(),
          phone: form.phone.trim(),
          password: form.password,
          role: "CUSTOMER",
          assignedStoreId: null,
          vehicleNumber: null,
        });
      } else {
        await login(form.email.trim(), form.password);
      }
    } catch (err: unknown) {
      setError(getErrorMessage(err));
      setSubmitting(false);
    }
  };

  const isBusy = activeEmail !== null || submitting;

  const formTitle = isRegister
    ? "Create an account"
    : isForgot
      ? "Forgot your password?"
      : isReset
        ? "Choose a new password"
        : "Welcome back";

  return (
    <div className="min-h-[calc(100dvh-56px)] flex flex-col">
      <main className="flex-1 flex items-start md:items-center justify-center px-4 pt-4 pb-2 md:py-8">
        <h1 className="sr-only md:hidden">Flyck sign in</h1>
        <div className="w-full max-w-4xl grid md:grid-cols-2 gap-6 items-stretch">
          {/* Left (md+): brand and demo accounts. On phones the navbar Roles button owns account switching. */}
          <section className="apple-card rounded-[24px] p-8 hidden md:flex flex-col justify-between gap-6">
            <div className="space-y-4">
              <span
                aria-hidden="true"
                className="inline-flex shrink-0 items-center justify-center"
                style={{ width: BRAND_MARK.width, height: BRAND_MARK.height }}
              >
                <img
                  src="/flyck-logo.png"
                  alt=""
                  draggable={false}
                  className="h-full w-full select-none object-contain"
                />
              </span>
              <h1 className="font-display text-4xl font-bold text-balance text-[var(--ink-primary)]">
                Everyday essentials, delivered in a flick.
              </h1>
              <p className="text-sm text-[var(--ink-secondary)] leading-relaxed">
                Sign in to browse the live catalog or switch between operational portals.
              </p>
            </div>

            {DEMO_ENABLED && (
              <div className="space-y-2">
                <h2 className="text-sm font-semibold text-[var(--ink-secondary)]">
                  Demo accounts, local only
                </h2>
                <div className="grid grid-cols-1 gap-2">
                  {DEMO_ACCOUNTS.map((acc) => {
                    const Icon = acc.icon;
                    const loading = activeEmail === acc.email;
                    return (
                      <Pressable
                        key={acc.email}
                        disabled={isBusy}
                        onClick={() => void handleQuickLogin(acc.email)}
                        className="flex w-full min-h-[56px] items-center gap-3 px-4 py-3 rounded-[12px] bg-[var(--surface-3)] hover:bg-[var(--flyck-studio-hover)] text-left cursor-pointer disabled:opacity-60"
                      >
                        <Icon className="w-4 h-4 text-[var(--ink-primary)] shrink-0" />
                        <span className="min-w-0 flex-1">
                          <span className="block text-sm font-semibold text-[var(--ink-primary)]">
                            {acc.label}
                          </span>
                          <span className="block truncate text-xs text-[var(--ink-secondary)]">
                            {acc.subtitle} • {acc.email}
                          </span>
                        </span>
                        {loading ? (
                          <Loader2 className="w-4 h-4 animate-spin text-[var(--ink-primary)] shrink-0" />
                        ) : (
                          <ArrowRight className="w-4 h-4 text-[var(--ink-muted)] shrink-0" />
                        )}
                      </Pressable>
                    );
                  })}
                </div>
              </div>
            )}
          </section>

          {/* Right: sign-in / sign-up form with live validation */}
          <section className="apple-card rounded-[24px] p-5 sm:p-8 flex flex-col justify-center gap-5 overflow-hidden">
            <div className="space-y-4">
              {(isSignIn || isRegister) && (
                <SegmentedTabs
                  label="Authentication mode"
                  value={mode}
                  onChange={(id) => handleModeChange(id as AuthMode)}
                  fullWidth
                  tabs={[
                    { id: "SIGN_IN", label: "Sign in" },
                    { id: "SIGN_UP", label: "Create account" },
                  ]}
                />
              )}
              <div className="space-y-1">
                <h2 className="font-display text-2xl font-bold text-[var(--ink-primary)]">
                  {formTitle}
                </h2>
                <p className="text-sm text-[var(--ink-secondary)]">
                  {isRegister
                    ? "Shop from your nearest dark store."
                    : isForgot
                      ? "Enter your account email and we will send reset instructions if it exists."
                      : isReset
                        ? "Your reset link is single use and expires in 30 minutes."
                        : "Use your email or phone number to continue."}
                </p>
              </div>
            </div>

          {error && (
            <div
              role="alert"
              className="p-3 rounded-[12px] bg-[var(--status-danger-soft)] text-[var(--status-danger)] text-xs font-medium"
            >
              {error}
            </div>
          )}

          {notice && (
            <div
              role="status"
              className="p-3 rounded-[12px] bg-[var(--status-success-soft)] text-[var(--status-success)] text-xs font-medium"
            >
              {notice}
            </div>
          )}

          <form
            key={mode}
            onSubmit={(e) => void handleSubmit(e)}
            className={`space-y-4 ${
              direction === "forward" ? "animate-slide-forward" : "animate-slide-backward"
            }`}
          >
            {isRegister && (
              <>
                <div>
                  <label
                    htmlFor="auth-name"
                    className="block text-xs font-medium text-[var(--ink-secondary)] mb-1"
                  >
                    Full name
                  </label>
                  <input
                    id="auth-name"
                    required
                    minLength={2}
                    value={form.name}
                    onChange={(e) => setForm({ ...form, name: e.target.value })}
                    placeholder="Your name"
                    className="input-field w-full h-11 px-3 rounded-[12px] text-sm"
                  />
                </div>
                <div>
                  <label
                    htmlFor="auth-phone"
                    className="block text-xs font-medium text-[var(--ink-secondary)] mb-1"
                  >
                    Phone number
                  </label>
                  <input
                    id="auth-phone"
                    required
                    value={form.phone}
                    onChange={(e) => setForm({ ...form, phone: e.target.value })}
                    placeholder="9876543210"
                    className="input-field w-full h-11 px-3 rounded-[12px] text-sm tabular-nums"
                  />
                </div>
              </>
            )}

            {!isReset && (
              <div>
                <label
                  htmlFor="auth-email"
                  className="block text-xs font-medium text-[var(--ink-secondary)] mb-1"
                >
                  {isForgot ? "Account email" : isRegister ? "Email address" : "Email or phone"}
                </label>
                <input
                  id="auth-email"
                  type={isForgot ? "email" : "text"}
                  required
                  value={form.email}
                  onChange={(e) => setForm({ ...form, email: e.target.value })}
                  placeholder="name@example.com"
                  className="input-field w-full h-11 px-3 rounded-[12px] text-sm"
                />
              </div>
            )}

            {!isForgot && !isReset && (
              <div>
                <div className="flex items-baseline justify-between mb-1">
                  <label
                    htmlFor="auth-password"
                    className="block text-xs font-medium text-[var(--ink-secondary)]"
                  >
                    Password
                  </label>
                  {isSignIn && (
                    <button
                      type="button"
                      onClick={() => handleModeChange("FORGOT")}
                      className="-my-2 -mr-2 px-2 py-2 text-xs font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                    >
                      Forgot password?
                    </button>
                  )}
                </div>
                <div className="relative">
                  <input
                    id="auth-password"
                    type={showPassword ? "text" : "password"}
                    required
                    minLength={isRegister ? 8 : 1}
                    value={form.password}
                    onChange={(e) => setForm({ ...form, password: e.target.value })}
                    className="input-field w-full h-11 pl-3 pr-12 rounded-[12px] text-sm"
                  />
                  <button
                    type="button"
                    onClick={() => setShowPassword((prev) => !prev)}
                    aria-label={showPassword ? "Hide password" : "Show password"}
                    className="btn-tactile absolute inset-y-0 right-0 w-11 flex items-center justify-center rounded-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
                  >
                    <MorphIcon
                      active={showPassword}
                      size={16}
                      iconA={<Eye className="w-4 h-4" />}
                      iconB={<EyeOff className="w-4 h-4" />}
                    />
                  </button>
                </div>
              </div>
            )}

            {isReset && (
              <>
                <div>
                  <label
                    htmlFor="auth-new-password"
                    className="block text-xs font-medium text-[var(--ink-secondary)] mb-1"
                  >
                    New password
                  </label>
                  <div className="relative">
                    <input
                      id="auth-new-password"
                      type={showPassword ? "text" : "password"}
                      required
                      minLength={8}
                      value={newPassword}
                      onChange={(e) => setNewPassword(e.target.value)}
                      placeholder="At least 8 characters"
                      className="input-field w-full h-11 pl-3 pr-12 rounded-[12px] text-sm"
                    />
                    <button
                      type="button"
                      onClick={() => setShowPassword((prev) => !prev)}
                      aria-label={showPassword ? "Hide password" : "Show password"}
                      className="btn-tactile absolute inset-y-0 right-0 w-11 flex items-center justify-center rounded-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
                    >
                      <MorphIcon
                        active={showPassword}
                        size={16}
                        iconA={<Eye className="w-4 h-4" />}
                        iconB={<EyeOff className="w-4 h-4" />}
                      />
                    </button>
                  </div>
                </div>
                <div>
                  <label
                    htmlFor="auth-new-confirm"
                    className="block text-xs font-medium text-[var(--ink-secondary)] mb-1"
                  >
                    Confirm new password
                  </label>
                  <input
                    id="auth-new-confirm"
                    type={showPassword ? "text" : "password"}
                    required
                    minLength={8}
                    value={confirmNewPassword}
                    onChange={(e) => setConfirmNewPassword(e.target.value)}
                    className="input-field w-full h-11 px-3 rounded-[12px] text-sm"
                  />
                </div>
              </>
            )}

            {isRegister && (
              <>
                <div>
                  <label
                    htmlFor="auth-confirm"
                    className="block text-xs font-medium text-[var(--ink-secondary)] mb-1"
                  >
                    Confirm password
                  </label>
                  <input
                    id="auth-confirm"
                    type={showPassword ? "text" : "password"}
                    required
                    value={form.confirmPassword}
                    onChange={(e) =>
                      setForm({ ...form, confirmPassword: e.target.value })
                    }
                    className="input-field w-full h-11 px-3 rounded-[12px] text-sm"
                  />
                </div>

                {/* Live keystroke password checklist with SVG CheckmarkDraw */}
                <div
                  className="grid grid-cols-1 sm:grid-cols-2 gap-2 pt-1"
                  aria-live="polite"
                >
                  {pwChecks.map((check) => (
                    <div
                      key={check.key}
                      className={`flex items-center gap-2 text-[11px] transition-colors ${
                        check.met
                          ? "text-[var(--status-success)] font-medium"
                          : "text-[var(--ink-muted)]"
                      }`}
                    >
                      <CheckmarkDraw
                        checked={check.met}
                        size={14}
                        strokeWidth={2}
                        color={check.met ? "var(--status-success)" : "var(--ink-muted)"}
                      />
                      <span>{check.label}</span>
                    </div>
                  ))}
                </div>
              </>
            )}

            <Pressable
              type="submit"
              disabled={isBusy}
              className="w-full h-12 rounded-full apple-btn-primary text-sm font-bold flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50"
            >
              {submitting && <Loader2 className="w-4 h-4 animate-spin" />}
              {submitting
                ? "Please wait…"
                : isForgot
                  ? "Send reset link"
                  : isReset
                    ? "Reset password"
                    : isRegister
                      ? "Create account"
                      : "Continue"}
            </Pressable>

            {(isForgot || isReset) && (
              <button
                type="button"
                onClick={() => handleModeChange("SIGN_IN")}
                className="w-full min-h-[44px] rounded-full bg-[var(--surface-3)] text-[13px] font-semibold text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
              >
                Back to sign in
              </button>
            )}
          </form>
        </section>
      </div>
      </main>
      <Footer />
    </div>
  );
}
