const POLICY_LINKS = [
  { href: "#/privacy", label: "Privacy Policy" },
  { href: "#/terms", label: "Terms of Service" },
  { href: "#/refund", label: "Refund & Cancellation" },
  { href: "#/contact", label: "Contact / Grievance" },
];

export default function Footer({ embedded = false }: { embedded?: boolean }) {
  return (
    <footer
      className={`${
        embedded ? "w-full" : "max-w-[1440px] mx-auto px-4 sm:px-6"
      } py-8 mt-8 border-t apple-hairline space-y-3 text-[11px] text-[var(--ink-muted)]`}
    >
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-2">
        <div>Flyck — Everyday essentials, delivered in a flick.</div>
        <nav aria-label="Policy and trust" className="flex flex-wrap items-center gap-x-4 gap-y-1">
          {POLICY_LINKS.map((link) => (
            <a
              key={link.href}
              href={link.href}
              className="underline-offset-2 hover:text-[var(--ink-primary)] hover:underline"
            >
              {link.label}
            </a>
          ))}
        </nav>
      </div>
      <div className="leading-relaxed">
        Academic / C-DAC demonstration deployment. Catalog inventory &amp; pricing are illustrative; invoices display DEMO GSTIN
        and are not valid tax filing documents. Selected verified product photos from{" "}
        <a
          href="https://world.openfoodfacts.org/"
          target="_blank"
          rel="noreferrer"
          className="underline hover:text-[var(--ink-primary)]"
        >
          Open Food Facts
        </a>{" "}
        (ODbL / DbCL / CC BY-SA 3.0).
      </div>
    </footer>
  );
}
