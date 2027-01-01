const inrWhole = new Intl.NumberFormat("en-IN", {
  style: "currency",
  currency: "INR",
  maximumFractionDigits: 0,
});

const inrPaise = new Intl.NumberFormat("en-IN", {
  style: "currency",
  currency: "INR",
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

/**
 * Rupee amount with Indian digit grouping (₹12,03,450). Whole rupees drop the decimals;
 * amounts with paise keep two. Pass `decimals` to force either form.
 */
export function formatINR(amount: number, decimals?: 0 | 2): string {
  if (!Number.isFinite(amount)) return inrWhole.format(0);
  const wholeRupees = Math.round(amount * 100) % 100 === 0;
  const useWhole = decimals === undefined ? wholeRupees : decimals === 0;
  return (useWhole ? inrWhole : inrPaise).format(amount);
}

const plainFormatters = new Map<number, Intl.NumberFormat>();

/** Indian-grouped number with a fixed number of decimals. */
export function formatNumber(value: number, decimals = 0): string {
  let formatter = plainFormatters.get(decimals);
  if (!formatter) {
    formatter = new Intl.NumberFormat("en-IN", {
      minimumFractionDigits: decimals,
      maximumFractionDigits: decimals,
    });
    plainFormatters.set(decimals, formatter);
  }
  return formatter.format(Number.isFinite(value) ? value : 0);
}
