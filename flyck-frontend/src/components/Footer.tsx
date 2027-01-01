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
        embedded ? "w-full" : "max-w-[1440px] mx-auto w-full px-4 sm:px-6"
      } pt-6 pb-8 mt-4 sm:mt-8 border-t apple-hairline space-y-4 text-xs text-[var(--ink-secondary)]`}
    >
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>Flyck: everyday essentials, delivered in a flick.</div>
        <nav
          aria-label="Policy and trust"
          className="grid grid-cols-2 gap-x-4 gap-y-0.5 sm:flex sm:flex-wrap sm:items-center sm:gap-x-6"
        >
          {POLICY_LINKS.map((link) => (
            <a
              key={link.href}
              href={link.href}
              className="py-1.5 underline-offset-2 hover:text-[var(--ink-primary)] hover:underline"
            >
              {link.label}
            </a>
          ))}
        </nav>
      </div>
      <p className="leading-relaxed text-[var(--ink-muted)]">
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
      </p>
    </footer>
  );
}
