import { lazy, Suspense, useCallback, useEffect, useState } from "react";
import { Loader2 } from "lucide-react";
import { AnimatePresence } from "motion/react";
import { AuthProvider, useAuth } from "./context/AuthContext";
import { ThemeProvider } from "./context/ThemeContext";
import { ToastProvider } from "./components/Toast";
import Navbar from "./components/Navbar";
import CockpitModal from "./components/CockpitModal";
import ErrorBoundary from "./components/ErrorBoundary";
import { FlyckSplash } from "./components/FlyckSplash";
import PolicyPage, {
  resolvePolicyFromLocation,
  type PolicySlug,
} from "./pages/PolicyPage";

const AuthPage = lazy(() => import("./pages/AuthPage"));
const CustomerPage = lazy(() => import("./pages/CustomerPage"));
const PickerPage = lazy(() => import("./pages/PickerPage"));
const RiderPage = lazy(() => import("./pages/RiderPage"));
const AdminPage = lazy(() => import("./pages/AdminPage"));

const SPLASH_SEEN_KEY = "flyck_splash_seen";

/** Plays once per tab session. Open any URL with `?splash=1` to replay it on demand. */
function shouldShowSplash(): boolean {
  if (new URLSearchParams(window.location.search).get("splash") === "1") {
    return true;
  }
  try {
    return sessionStorage.getItem(SPLASH_SEEN_KEY) !== "1";
  } catch {
    return true;
  }
}

function PageFallback() {
  return (
    <div className="min-h-[60dvh] flex items-center justify-center text-[var(--flyck-text-secondary)] text-sm gap-2">
      <Loader2 className="w-4 h-4 animate-spin" /> Loading Flyck...
    </div>
  );
}

function RoleRouter({ onOpenCockpit }: { onOpenCockpit: () => void }) {
  const { auth } = useAuth();

  if (!auth) {
    return (
      <>
        <Navbar onOpenCockpit={onOpenCockpit} />
        <Suspense fallback={<PageFallback />}>
          <AuthPage />
        </Suspense>
      </>
    );
  }

  if (auth.role === "CUSTOMER") {
    return (
      <Suspense fallback={<PageFallback />}>
        <CustomerPage onOpenCockpit={onOpenCockpit} />
      </Suspense>
    );
  }

  return (
    <>
      <Navbar onOpenCockpit={onOpenCockpit} />
      <Suspense fallback={<PageFallback />}>
        {auth.role === "PICKER" && <PickerPage />}
        {auth.role === "RIDER" && <RiderPage />}
        {auth.role === "ADMIN" && <AdminPage />}
      </Suspense>
    </>
  );
}

export default function App() {
  const [cockpitOpen, setCockpitOpen] = useState(false);
  const [policySlug, setPolicySlug] = useState<PolicySlug | null>(() =>
    resolvePolicyFromLocation(),
  );
  const [showSplash, setShowSplash] = useState(shouldShowSplash);

  const handleSplashComplete = useCallback(() => {
    try {
      sessionStorage.setItem(SPLASH_SEEN_KEY, "1");
    } catch {
      /* storage blocked */
    }
    setShowSplash(false);
  }, []);

  useEffect(() => {
    const onHashChange = () => setPolicySlug(resolvePolicyFromLocation());
    window.addEventListener("hashchange", onHashChange);
    return () => window.removeEventListener("hashchange", onHashChange);
  }, []);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.ctrlKey && e.shiftKey && e.key.toLowerCase() === "d") {
        e.preventDefault();
        setCockpitOpen((prev) => !prev);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, []);

  return (
    <ErrorBoundary>
      <ThemeProvider>
        <AuthProvider>
          <ToastProvider>
            <div className="min-h-[100dvh] bg-[var(--flyck-bg)] text-[var(--flyck-text)]">
              {policySlug ? (
                <>
                  <Navbar onOpenCockpit={() => setCockpitOpen(true)} />
                  <PolicyPage slug={policySlug} />
                </>
              ) : (
                <RoleRouter onOpenCockpit={() => setCockpitOpen(true)} />
              )}
              <CockpitModal
                open={cockpitOpen}
                onClose={() => setCockpitOpen(false)}
              />
              <AnimatePresence>
                {showSplash && (
                  <FlyckSplash onComplete={handleSplashComplete} />
                )}
              </AnimatePresence>
            </div>
          </ToastProvider>
        </AuthProvider>
      </ThemeProvider>
    </ErrorBoundary>
  );
}
