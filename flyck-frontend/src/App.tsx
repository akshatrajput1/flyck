import { lazy, Suspense, useEffect, useState } from "react";
import { Loader2 } from "lucide-react";
import { AuthProvider, useAuth } from "./context/AuthContext";
import { ThemeProvider } from "./context/ThemeContext";
import { ToastProvider } from "./components/Toast";
import Navbar from "./components/Navbar";
import CockpitModal from "./components/CockpitModal";
import ErrorBoundary from "./components/ErrorBoundary";
import PolicyPage, { resolvePolicyFromLocation, type PolicySlug } from "./pages/PolicyPage";

const AuthPage = lazy(() => import("./pages/AuthPage"));
const CustomerPage = lazy(() => import("./pages/CustomerPage"));
const PickerPage = lazy(() => import("./pages/PickerPage"));
const RiderPage = lazy(() => import("./pages/RiderPage"));
const AdminPage = lazy(() => import("./pages/AdminPage"));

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
  const [policySlug, setPolicySlug] = useState<PolicySlug | null>(() => resolvePolicyFromLocation());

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
            </div>
          </ToastProvider>
        </AuthProvider>
      </ThemeProvider>
    </ErrorBoundary>
  );
}
