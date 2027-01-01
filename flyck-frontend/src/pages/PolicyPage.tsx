import { ArrowLeft, ShieldCheck, FileText, RotateCcw, LifeBuoy } from "lucide-react";
import Footer from "../components/Footer";

export type PolicySlug = "privacy" | "terms" | "refund" | "contact";

interface PolicyLink {
  slug: PolicySlug;
  label: string;
  icon: typeof ShieldCheck;
}

export const POLICY_LINKS: PolicyLink[] = [
  { slug: "privacy", label: "Privacy Policy", icon: ShieldCheck },
  { slug: "terms", label: "Terms of Service", icon: FileText },
  { slug: "refund", label: "Refund & Cancellation", icon: RotateCcw },
  { slug: "contact", label: "Contact / Grievance", icon: LifeBuoy },
];

interface PolicySection {
  heading: string;
  paragraphs: string[];
  bullets?: string[];
}

interface PolicyDocument {
  title: string;
  updated: string;
  intro: string;
  sections: PolicySection[];
}

const DOCS: Record<PolicySlug, PolicyDocument> = {
  privacy: {
    title: "Privacy Policy",
    updated: "Academic demo build",
    intro:
      "Flyck is an academic / C-DAC demonstration deployment. This policy explains what data the demo stores and how it is handled. It is a project document, not a legal notice from a registered company.",
    sections: [
      {
        heading: "What we store",
        paragraphs: [
          "To demonstrate dark-store grocery flows, the demo stores the account details you enter (name, email, phone, hashed password), delivery addresses and map coordinates, cart and order history, and support/chat transcripts.",
        ],
        bullets: [
          "Authentication and role data for Customer, Picker, Rider and Admin demo accounts.",
          "Order, payment-test, refund, GST invoice and replenishment records needed for the workflow.",
          "Media you upload for claims (catalog/packed bag/delivery photos, optional rotation video) stored in the configured local or object storage.",
          "Operational metrics exposed only to authenticated ADMIN users or an internally configured Prometheus scraper.",
        ],
      },
      {
        heading: "How data is used",
        paragraphs: [
          "Data is used only to run and evaluate the demonstration: nearest dark-store selection, FEFO batch allocation, order fulfilment, AI support responses, and administrative operations. The demo does not sell personal data and does not use it for third-party advertising.",
        ],
      },
      {
        heading: "Third-party processing",
        paragraphs: [
          "Depending on deployment configuration, the demo may call Razorpay Test Mode for payment flows, Groq (or a local fallback) for AI support text, OpenStreetMap/OSRM for map tiles and routing, and Open Food Facts imagery references. When an external key is not configured, the corresponding feature falls back or is disabled.",
        ],
      },
      {
        heading: "Retention and deletion",
        paragraphs: [
          "This is a non-production deployment maintained for academic evaluation. Data may be reset or cleared by the deployment operator at any time. To request removal of demo account data, use the contact channel described on the Contact / Grievance page.",
        ],
      },
    ],
  },
  terms: {
    title: "Terms of Service",
    updated: "Academic demo build",
    intro:
      "By using this Flyck deployment you acknowledge that it is an academic / C-DAC demonstration and not a commercial grocery service.",
    sections: [
      {
        heading: "Demonstration only",
        paragraphs: [
          "Catalog items, stock levels, prices, delivery estimates, surge fees, and replenishment events are illustrative and may be synthetic. No real goods are sold or delivered, and no commercial SLA, uptime guarantee, or delivery commitment applies.",
        ],
      },
      {
        heading: "Payments and invoices",
        paragraphs: [
          "Online payments are processed in Razorpay Test Mode (or the local demo payment provider) when configured; no real money is captured in the default setup. GST invoices are clearly marked with DEMO GSTIN and are not valid tax filing documents.",
        ],
      },
      {
        heading: "Acceptable use",
        paragraphs: [
          "You agree not to misuse the demo APIs, attempt to access other users' data, bypass role checks, upload harmful content, or probe the deployment outside the intended evaluation scope.",
        ],
      },
      {
        heading: "Changes and availability",
        paragraphs: [
          "Features, endpoints, demo data, and these terms may change or be removed at any time as the project evolves. The deployment may be unavailable during maintenance or evaluation windows.",
        ],
      },
    ],
  },
  refund: {
    title: "Refund & Cancellation Policy",
    updated: "Academic demo build",
    intro:
      "This page describes how cancellation and refund logic works in the Flyck demonstration. Amounts are illustrative and payments run in test/demo mode unless a deployment operator explicitly configures live keys.",
    sections: [
      {
        heading: "Order cancellation",
        paragraphs: [
          "Customers can cancel an order before picking starts. Once an order moves to PICKING or later, cancellation is no longer offered. An AI support confirmation step may preview the eligible refund amount before cancelling on your behalf.",
        ],
        bullets: [
          "Cancelled prepaid orders are routed through the payment provider's refund path (Razorpay Test Mode when enabled).",
          "Cash-on-delivery orders marked cancelled require no payment reversal.",
          "Cart quotes, soft locks, and checkout reservations expire automatically and release held inventory.",
        ],
      },
      {
        heading: "Missing, damaged or expired items",
        paragraphs: [
          "After delivery, item issues can be raised through the Support flow. Claims may be auto-evaluated or escalated to the Admin Support Queue, where an operator can approve a full or partial refund. Demo forensics checks (EXIF, perceptual hash, multimodal heuristics) are advisory signals and can require a human decision.",
        ],
      },
      {
        heading: "Refund timing",
        paragraphs: [
          "In this demo, refund state changes are recorded immediately in the application database and dispatched to the configured provider in test mode. Actual bank settlement timelines depend on the provider and do not apply to simulated demo payments.",
        ],
      },
    ],
  },
  contact: {
    title: "Contact / Grievance",
    updated: "Academic demo build",
    intro:
      "Flyck is maintained as an academic / C-DAC demonstration project. No registered company, physical office address, or statutory grievance officer is represented by this deployment.",
    sections: [
      {
        heading: "Support within the app",
        paragraphs: [
          "Signed-in customers can use the in-app AI Support drawer for order status, restock ETA, invoice lookup, cancellation, and item claims. Issues requiring human review are escalated to the Admin Support Queue shown in the Admin portal.",
        ],
      },
      {
        heading: "Contacting the project maintainers",
        paragraphs: [
          "For evaluation, access, or data-removal requests, use the contact channel provided by the deployment operator or the project repository where this build was delivered. Because this is a demo environment, no statutory grievance response timeline applies.",
        ],
      },
      {
        heading: "Grievance notes",
        paragraphs: [
          "If a support ticket is escalated, its reference (for example FLYCK-TKT-xxxx) is shown in the chat and stored with the ticket. Quote that reference when contacting the operator. Demo invoices display DEMO GSTIN and are not tax filing documents.",
        ],
      },
    ],
  },
};

function slugFromHash(): PolicySlug | null {
  if (typeof window === "undefined") return null;
  const hash = window.location.hash.replace(/^#\/?/, "").toLowerCase();
  if (hash === "privacy" || hash === "terms" || hash === "refund" || hash === "contact") {
    return hash;
  }
  return null;
}

export function resolvePolicyFromLocation(): PolicySlug | null {
  return slugFromHash();
}

export default function PolicyPage({ slug }: { slug: PolicySlug }) {
  const doc = DOCS[slug];

  return (
    <div className="min-h-[calc(100dvh-56px)] flex flex-col">
      <main className="flex-1 w-full max-w-[1440px] mx-auto px-4 sm:px-6 py-6 sm:py-10">
        <div className="mx-auto w-full max-w-prose space-y-8">
          <a
            href="#/"
            className="btn-tactile inline-flex min-h-[44px] items-center gap-1.5 -ml-2 px-2 text-sm font-semibold text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
          >
            <ArrowLeft className="w-4 h-4" /> Back to Flyck
          </a>

          <nav
            aria-label="Policy pages"
            className="-mx-1 flex gap-1.5 overflow-x-auto px-1 pb-1 [scrollbar-width:none]"
          >
            {POLICY_LINKS.map((link) => {
              const Icon = link.icon;
              const active = link.slug === slug;
              return (
                <a
                  key={link.slug}
                  href={`#/${link.slug}`}
                  aria-current={active ? "page" : undefined}
                  className={`btn-tactile inline-flex min-h-[44px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-4 text-[13px] font-semibold ${
                    active
                      ? "bg-[var(--brand-soft)] text-[var(--brand-ink)]"
                      : "text-[var(--ink-secondary)] hover:bg-[var(--surface-3)] hover:text-[var(--ink-primary)]"
                  }`}
                >
                  <Icon className="w-3.5 h-3.5" />
                  {link.label}
                </a>
              );
            })}
          </nav>

          <article className="space-y-8">
            <header className="space-y-3">
              <h1 className="font-display text-3xl sm:text-4xl font-bold text-balance text-[var(--ink-primary)]">
                {doc.title}
              </h1>
              <p className="text-sm text-[var(--ink-secondary)]">{doc.updated}</p>
              <p className="text-base leading-relaxed text-[var(--ink-secondary)]">{doc.intro}</p>
            </header>

            <div className="space-y-8">
              {doc.sections.map((section) => (
                <section key={section.heading} className="space-y-2">
                  <h2 className="font-display text-xl font-bold text-[var(--ink-primary)]">
                    {section.heading}
                  </h2>
                  {section.paragraphs.map((paragraph, idx) => (
                    <p key={idx} className="text-[15px] leading-relaxed text-[var(--ink-secondary)]">
                      {paragraph}
                    </p>
                  ))}
                  {section.bullets && section.bullets.length > 0 && (
                    <ul className="list-disc space-y-1 pl-5 text-[15px] leading-relaxed text-[var(--ink-secondary)]">
                      {section.bullets.map((bullet, idx) => (
                        <li key={idx}>{bullet}</li>
                      ))}
                    </ul>
                  )}
                </section>
              ))}
            </div>

            <p className="rounded-[16px] bg-[var(--surface-3)] p-4 text-sm leading-relaxed text-[var(--ink-secondary)]">
              Flyck is an academic / C-DAC demonstration deployment. No real company, address, or statutory registration is claimed;
              invoices use DEMO GSTIN and are not valid tax filing documents. Payments run in test/demo mode unless the operator configures live keys.
            </p>
          </article>
        </div>
      </main>
      <Footer />
    </div>
  );
}
