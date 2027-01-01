import { useRef, useState, type ReactNode } from "react";
import { Carrot, Coffee, Croissant, Milk, Minus, Moon, Plus, Sun, Wheat } from "lucide-react";
import { ThemeProvider, useTheme } from "../context/ThemeContext";
import {
  Collapse,
  CountUp,
  GenieDialog,
  Magnetic,
  Pressable,
  SegmentedTabs,
  Spotlight,
  StaggerIn,
  TextMorph,
} from "../motion";
import { formatINR } from "../lib/format";

/*
 * Dev-only design gallery, served at /__design by `vite dev`.
 * main.tsx loads it behind `import.meta.env.DEV`, so it is removed from production builds.
 */

const PINE = [50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 950];
const NEUTRAL = [25, 50, 100, 200, 300, 400, 500, 600, 700, 800, 850, 900, 925, 950];

function Swatches({ prefix, steps }: { prefix: string; steps: number[] }) {
  return (
    <div className="grid grid-cols-[repeat(auto-fit,minmax(64px,1fr))] gap-1.5">
      {steps.map((step) => (
        <div
          key={step}
          className="h-16 rounded-[12px] border border-[var(--border-subtle)] p-2 text-[11px] font-medium tabular-nums text-[var(--ink-primary)] mix-blend-normal"
          style={{ background: `var(--${prefix}-${step})` }}
        >
          <span className="rounded bg-[var(--surface-1)]/80 px-1">{step}</span>
        </div>
      ))}
    </div>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="space-y-4 border-t border-[var(--border-subtle)] py-10">
      <h2 className="font-display text-2xl font-bold">{title}</h2>
      {children}
    </section>
  );
}

function Gallery() {
  const { theme, toggleTheme } = useTheme();
  const [tab, setTab] = useState("delivery");
  const [open, setOpen] = useState(false);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [added, setAdded] = useState(false);
  const [qty, setQty] = useState(2);
  const openerRef = useRef<HTMLButtonElement>(null);

  const tints = [
    { name: "Sage", bg: "var(--tint-sage)", Icon: Carrot },
    { name: "Oat", bg: "var(--tint-oat)", Icon: Wheat },
    { name: "Clay", bg: "var(--tint-clay)", Icon: Croissant },
    { name: "Stone", bg: "var(--tint-stone)", Icon: Milk },
    { name: "Sage", bg: "var(--tint-sage)", Icon: Coffee },
  ];

  return (
    <main className="mx-auto max-w-5xl px-4 pb-24 sm:px-6">
      <header className="flex items-start justify-between gap-4 py-10">
        <div>
          <p className="text-sm font-semibold text-[var(--accent-text-safe)]">Phase 1 design gallery (dev only)</p>
          <h1 className="font-display text-4xl font-bold sm:text-5xl">Forest Pine and Warm Market</h1>
        </div>
        <button
          type="button"
          onClick={(event) => toggleTheme(event)}
          aria-label={`Switch to ${theme === "light" ? "dark" : "light"} theme`}
          className="btn-tactile flex h-11 w-11 shrink-0 cursor-pointer items-center justify-center rounded-full border border-[var(--border-strong)] bg-[var(--surface-1)]"
        >
          {theme === "light" ? <Moon className="h-4 w-4" /> : <Sun className="h-4 w-4" />}
        </button>
      </header>

      <Section title="Palette">
        <Swatches prefix="pine" steps={PINE} />
        <Swatches prefix="neutral" steps={NEUTRAL} />
        <div className="flex flex-wrap gap-3">
          {[
            ["Gold 400", "var(--gold-400)"],
            ["Gold 500", "var(--gold-500)"],
            ["Gold 100", "var(--gold-100)"],
            ["Lime 300", "var(--lime-300)"],
          ].map(([name, color]) => (
            <div key={name} className="flex items-center gap-2 text-sm">
              <span className="h-8 w-8 rounded-full border border-[var(--border-subtle)]" style={{ background: color }} />
              {name}
            </div>
          ))}
        </div>
      </Section>

      <Section title="Surfaces and elevation">
        <div className="rounded-[28px] bg-[var(--surface-0)] p-5">
          <div className="rounded-[20px] border border-[var(--border-subtle)] bg-[var(--surface-1)] p-4 shadow-[var(--shadow-card),var(--rim)]">
            <p className="font-semibold">Card</p>
            <div className="mt-3 rounded-[16px] border border-[var(--border-subtle)] bg-[var(--surface-2)] p-3 shadow-[var(--shadow-overlay),var(--rim)]">
              <p className="text-sm text-[var(--ink-secondary)]">Popup, the lightest tier</p>
            </div>
            <button type="button" className="apple-btn-primary btn-tactile mt-4 h-11 cursor-pointer rounded-full px-5 text-sm font-semibold">
              Add to Bag
            </button>
          </div>
        </div>
      </Section>

      <Section title="Type and numerals">
        <p className="font-display text-5xl font-bold">Market-fresh in minutes.</p>
        <p className="max-w-prose text-[var(--ink-secondary)]">
          Inter Display for headings, Inter for everything else, both self-hosted from /fonts.
        </p>
        <div id="numerals-check" className="grid gap-2 text-2xl font-bold sm:grid-cols-2">
          <p>
            <span className="block text-xs font-medium text-[var(--ink-muted)]">zero on, tnum on (class .num)</span>
            <span id="num-on" className="num">
              {formatINR(1203450)} 1000 0101
            </span>
          </p>
          <p>
            <span className="block text-xs font-medium text-[var(--ink-muted)]">zero off, tnum off</span>
            <span id="num-off" style={{ fontFeatureSettings: '"zero" 0, "tnum" 0' }}>
              {formatINR(1203450)} 1000 0101
            </span>
          </p>
        </div>
      </Section>

      <Section title="Aisle tints">
        <div className="flex flex-wrap gap-4">
          {tints.map(({ name, bg, Icon }, index) => (
            <div key={index} className="flex flex-col items-center gap-2 text-xs font-medium">
              <span
                className="flex h-16 w-16 items-center justify-center rounded-full"
                style={{ background: bg, color: "var(--tint-ink)" }}
              >
                <Icon className="h-6 w-6" strokeWidth={1.75} />
              </span>
              {name}
            </div>
          ))}
        </div>
      </Section>

      <Section title="Motion kit">
        <div className="grid gap-6 md:grid-cols-2">
          <div className="space-y-3 rounded-[20px] border border-[var(--border-subtle)] bg-[var(--surface-1)] p-5 shadow-[var(--shadow-card),var(--rim)]">
            <h3 className="font-semibold">Pressable and Magnetic</h3>
            <div className="flex flex-wrap items-center gap-3">
              <Pressable
                onClick={() => setAdded((v) => !v)}
                className="apple-btn-primary h-11 min-w-28 cursor-pointer rounded-full px-5 text-sm font-semibold"
              >
                <TextMorph text={added ? "Added" : "Add"} />
              </Pressable>
              <Magnetic>
                <span className="apple-btn-primary inline-flex h-11 items-center rounded-full px-5 text-sm font-semibold">
                  Magnetic CTA
                </span>
              </Magnetic>
            </div>
          </div>

          <div className="space-y-3 rounded-[20px] border border-[var(--border-subtle)] bg-[var(--surface-1)] p-5 shadow-[var(--shadow-card),var(--rim)]">
            <h3 className="font-semibold">CountUp</h3>
            <div className="flex items-center gap-3">
              <Pressable
                aria-label="Decrease"
                onClick={() => setQty((v) => Math.max(0, v - 1))}
                className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full border border-[var(--border-strong)]"
              >
                <Minus className="h-4 w-4" />
              </Pressable>
              <CountUp value={qty * 1203.5} kind="inr" className="min-w-36 text-center text-2xl font-bold" />
              <Pressable
                aria-label="Increase"
                onClick={() => setQty((v) => v + 1)}
                className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full border border-[var(--border-strong)]"
              >
                <Plus className="h-4 w-4" />
              </Pressable>
            </div>
          </div>

          <Spotlight className="rounded-[28px] bg-[var(--banner-bg)] p-6 text-[var(--banner-ink)] shadow-[var(--shadow-card),var(--rim)]">
            <h3 className="font-display text-2xl font-bold">Spotlight banner</h3>
            <p className="mt-1 text-sm text-[var(--banner-ink-muted)]">Move the pointer across this panel.</p>
          </Spotlight>

          <div className="space-y-3 rounded-[20px] border border-[var(--border-subtle)] bg-[var(--surface-1)] p-5 shadow-[var(--shadow-card),var(--rim)]">
            <h3 className="font-semibold">Tabs and Collapse</h3>
            <SegmentedTabs
              label="Fulfilment"
              value={tab}
              onChange={setTab}
              tabs={[
                { id: "delivery", label: "Delivery" },
                { id: "pickup", label: "Pickup" },
                { id: "scheduled", label: "Scheduled" },
              ]}
            />
            <div>
              <button
                type="button"
                aria-expanded={open}
                onClick={() => setOpen((v) => !v)}
                className="btn-tactile cursor-pointer text-sm font-semibold text-[var(--accent-text-safe)]"
              >
                {open ? "Hide details" : "Show details"}
              </button>
              <Collapse open={open}>
                <p className="pt-2 text-sm text-[var(--ink-secondary)]">
                  Rows open with grid-template-rows, never with height.
                </p>
              </Collapse>
            </div>
          </div>

          <div className="space-y-3 rounded-[20px] border border-[var(--border-subtle)] bg-[var(--surface-1)] p-5 shadow-[var(--shadow-card),var(--rim)]">
            <h3 className="font-semibold">GenieDialog</h3>
            <button
              ref={openerRef}
              type="button"
              onClick={() => setDialogOpen(true)}
              className="apple-btn-primary btn-tactile h-11 cursor-pointer rounded-full px-5 text-sm font-semibold"
            >
              Open dialog
            </button>
            <GenieDialog
              open={dialogOpen}
              onClose={() => setDialogOpen(false)}
              originRef={openerRef}
              label="Delivery details"
              className="w-[min(92vw,420px)] rounded-[28px] border border-[var(--border-subtle)] bg-[var(--surface-2)] p-6 text-[var(--ink-primary)] shadow-[var(--shadow-overlay),var(--rim)]"
            >
              <h3 className="font-display text-xl font-bold">Delivery details</h3>
              <p className="mt-2 text-sm text-[var(--ink-secondary)]">
                Focus is trapped, Escape and the backdrop close it, and focus returns to the opener.
              </p>
              <button
                type="button"
                onClick={() => setDialogOpen(false)}
                className="apple-btn-primary btn-tactile mt-5 h-11 cursor-pointer rounded-full px-5 text-sm font-semibold"
              >
                Done
              </button>
            </GenieDialog>
          </div>

          <StaggerIn
            storageKey="flyck-design-gallery-intro"
            className="grid gap-2 rounded-[20px] border border-[var(--border-subtle)] bg-[var(--surface-1)] p-5 shadow-[var(--shadow-card),var(--rim)]"
          >
            <h3 className="font-semibold">StaggerIn (first visit per session)</h3>
            <p className="text-sm text-[var(--ink-secondary)]">Row one</p>
            <p className="text-sm text-[var(--ink-secondary)]">Row two</p>
            <p className="text-sm text-[var(--ink-secondary)]">Row three</p>
          </StaggerIn>
        </div>
      </Section>
    </main>
  );
}

export default function DesignGallery() {
  return (
    <ThemeProvider>
      <div className="min-h-[100dvh] bg-[var(--surface-0)] text-[var(--ink-primary)]">
        <Gallery />
      </div>
    </ThemeProvider>
  );
}
