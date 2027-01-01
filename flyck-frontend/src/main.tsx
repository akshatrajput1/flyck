import { StrictMode, type ReactNode } from "react";
import { createRoot } from "react-dom/client";
import { MotionConfig } from "motion/react";
import "leaflet/dist/leaflet.css";
import "./index.css";
import App from "./App.tsx";

const root = createRoot(document.getElementById("root")!);

function render(node: ReactNode) {
  root.render(
    <StrictMode>
      <MotionConfig reducedMotion="user">{node}</MotionConfig>
    </StrictMode>,
  );
}

// The design gallery exists only in the dev server. `import.meta.env.DEV` is a build-time
// constant, so production builds drop this branch and the gallery module with it.
if (import.meta.env.DEV && window.location.pathname === "/__design") {
  void import("./dev/DesignGallery").then(({ default: DesignGallery }) => {
    render(<DesignGallery />);
  });
} else {
  render(<App />);
}
