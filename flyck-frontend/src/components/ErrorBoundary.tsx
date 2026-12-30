import { Component, type ErrorInfo, type ReactNode } from "react";

interface Props {
  children: ReactNode;
}

interface State {
  hasError: boolean;
  message: string;
}

export default class ErrorBoundary extends Component<Props, State> {
  state: State = { hasError: false, message: "" };

  static getDerivedStateFromError(error: Error): State {
    return {
      hasError: true,
      message: error?.message || "Something went wrong while rendering Flyck.",
    };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error("[Flyck ErrorBoundary]", error, info.componentStack);
  }

  private handleReload = () => {
    this.setState({ hasError: false, message: "" });
    window.location.reload();
  };

  render() {
    if (!this.state.hasError) {
      return this.props.children;
    }

    return (
      <div className="min-h-[100dvh] flex items-center justify-center px-4 bg-[var(--flyck-bg,#F2F4F1)] text-[var(--flyck-text,#1C1D20)]">
        <div className="w-full max-w-md rounded-[20px] p-6 border border-[var(--border-subtle,rgba(28,29,32,0.12))] bg-[var(--surface-1,#FFFFFF)] space-y-4 text-center">
          <div className="mx-auto w-11 h-11 rounded-full bg-[#FFC928] text-[#1C1D20] flex items-center justify-center text-lg font-bold">
            !
          </div>
          <div className="space-y-1.5">
            <h1 className="text-lg font-bold tracking-tight">
              We hit an unexpected snag
            </h1>
            <p className="text-xs text-[var(--ink-secondary,#6e6e73)] leading-relaxed">
              {this.state.message}
            </p>
          </div>
          <button
            type="button"
            onClick={this.handleReload}
            className="h-10 px-6 rounded-full bg-[#FFC928] text-[#1C1D20] text-sm font-bold cursor-pointer hover:brightness-95 transition"
          >
            Reload Flyck
          </button>
        </div>
      </div>
    );
  }
}
