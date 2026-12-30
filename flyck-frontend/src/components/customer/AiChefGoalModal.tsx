import { useState } from "react";
import { X, Loader2, ArrowLeftRight, ShoppingBag } from "lucide-react";
import { apiFetch, getErrorMessage } from "../../api/client";
import { useToast } from "../Toast";
import type { DishToCartResponse, GoalToCartResponse, ProductMatch } from "../../types/flyck";

interface AiChefGoalModalProps {
  open: boolean;
  initialTab: "DISH" | "GOAL";
  storeId: number;
  onClose: () => void;
  onAddItemsToCart: (
    items: Array<{ sku: string; quantity: number; name: string }>,
  ) => Promise<void>;
}

export default function AiChefGoalModal({
  open,
  initialTab,
  storeId,
  onClose,
  onAddItemsToCart,
}: AiChefGoalModalProps) {
  const { showToast } = useToast();
  const [tab, setTab] = useState<"DISH" | "GOAL">(initialTab);
  const [dishPrompt, setDishPrompt] = useState("High protein omelette");
  const [recipeUrl, setRecipeUrl] = useState("");
  const [diet, setDiet] = useState("ALL");
  const [excludeAllergen, setExcludeAllergen] = useState("");
  const [dishResult, setDishResult] = useState<DishToCartResponse | null>(null);
  const [checkedSkus, setCheckedSkus] = useState<Record<string, boolean>>({});
  const [swappedSku, setSwappedSku] = useState<Record<string, ProductMatch>>({});

  const [goalPrompt, setGoalPrompt] = useState("3-day veg prep, 110g protein/day, under ₹650");
  const [goalResult, setGoalResult] = useState<GoalToCartResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");

  if (!open) return null;

  const runDishPlanner = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    setError("");
    try {
      const res = await apiFetch<DishToCartResponse>("/ai/dish-to-cart", {
        method: "POST",
        body: JSON.stringify({
          storeId,
          prompt: recipeUrl.trim() ? null : dishPrompt,
          recipeUrl: recipeUrl.trim() || null,
          dietaryPreference: diet,
          excludeAllergen: excludeAllergen.trim() || null,
        }),
      });
      setDishResult(res);
      const next: Record<string, boolean> = {};
      res.coreItems.forEach((m) => { if (m.primaryMatch) next[m.ingredientName] = true; });
      res.pantryItems.forEach((m) => { if (m.primaryMatch) next[m.ingredientName] = false; });
      setCheckedSkus(next);
      setSwappedSku({});
    } catch (err: unknown) {
      setGoalResult(null);
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  const runGoalOptimizer = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    setError("");
    try {
      const res = await apiFetch<GoalToCartResponse>("/ai/goal-to-cart", {
        method: "POST",
        body: JSON.stringify({ storeId, prompt: goalPrompt }),
      });
      setGoalResult(res);
    } catch (err: unknown) {
      setGoalResult(null);
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  const addCheckedDishItems = async () => {
    if (!dishResult) return;
    const toAdd = [...dishResult.coreItems, ...dishResult.pantryItems]
      .filter((i) => checkedSkus[i.ingredientName])
      .map((i) => swappedSku[i.ingredientName] ?? i.primaryMatch)
      .filter((p): p is ProductMatch => Boolean(p))
      .map((p) => ({ sku: p.sku, quantity: 1, name: p.name }));
    if (toAdd.length === 0) {
      setError("Select at least one ingredient");
      return;
    }
    setLoading(true);
    try {
      await onAddItemsToCart(toAdd);
      showToast(`Added ${toAdd.length} item(s) to basket`);
      onClose();
    } catch (err: unknown) {
      setGoalResult(null);
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  const addGoalItems = async () => {
    if (!goalResult || goalResult.selectedItems.length === 0) return;
    setLoading(true);
    try {
      await onAddItemsToCart(
        goalResult.selectedItems.map((i) => ({ sku: i.sku, quantity: i.packs, name: i.name })),
      );
      showToast(`Added ${goalResult.selectedItems.length} optimized item(s)`);
      onClose();
    } catch (err: unknown) {
      setGoalResult(null);
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-end md:items-center justify-center bg-black/40 p-0 md:p-4">
      <div className="absolute inset-0" onClick={onClose} aria-hidden="true" />
      <div className="relative w-full md:max-w-2xl max-h-[90dvh] overflow-y-auto apple-sheet-glass border rounded-t-[18px] md:rounded-[18px] p-5 space-y-4 animate-apple-sheet">
        <div className="flex items-center justify-between gap-2">
          <div className="inline-flex p-1 rounded-full bg-[var(--flyck-studio)]">
            <button
              type="button"
              onClick={() => { setTab("DISH"); setError(""); }}
              className={`h-8 px-4 rounded-full text-xs font-semibold cursor-pointer ${
                tab === "DISH"
                  ? "bg-[var(--flyck-surface)] text-[var(--flyck-text)]"
                  : "text-[var(--flyck-text-secondary)]"
              }`}
            >
              Dish-to-Cart
            </button>
            <button
              type="button"
              onClick={() => { setTab("GOAL"); setError(""); }}
              className={`h-8 px-4 rounded-full text-xs font-semibold cursor-pointer ${
                tab === "GOAL"
                  ? "bg-[var(--flyck-surface)] text-[var(--flyck-text)]"
                  : "text-[var(--flyck-text-secondary)]"
              }`}
            >
              Goal-to-Cart
            </button>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="w-9 h-9 rounded-full bg-[var(--flyck-studio)] flex items-center justify-center cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {error && (
          <div className="p-3 rounded-[12px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] text-xs font-medium">
            {error}
          </div>
        )}

        {tab === "DISH" ? (
          <div className="space-y-4 text-xs">
            <form onSubmit={(e) => void runDishPlanner(e)} className="space-y-2.5">
              <div className="grid sm:grid-cols-2 gap-2">
                <input
                  value={dishPrompt}
                  onChange={(e) => setDishPrompt(e.target.value)}
                  placeholder="Dish name (e.g. Paneer sandwich)"
                  className="input-field h-10 px-3 rounded-[10px]"
                />
                <input
                  value={recipeUrl}
                  onChange={(e) => setRecipeUrl(e.target.value)}
                  placeholder="Or public recipe URL"
                  className="input-field h-10 px-3 rounded-[10px]"
                />
              </div>
              <div className="flex flex-wrap gap-2">
                <select
                  value={diet}
                  onChange={(e) => setDiet(e.target.value)}
                  className="input-field h-10 px-3 rounded-[10px]"
                >
                  <option value="ALL">All diets</option>
                  <option value="VEG">Veg only</option>
                  <option value="EGG">Eggetarian</option>
                </select>
                <input
                  value={excludeAllergen}
                  onChange={(e) => setExcludeAllergen(e.target.value)}
                  placeholder="Exclude allergen (e.g. PEANUTS)"
                  className="input-field flex-1 h-10 px-3 rounded-[10px]"
                />
                <button
                  type="submit"
                  disabled={loading}
                  className="h-10 px-5 rounded-full apple-btn-primary font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                >
                  {loading && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                  Plan
                </button>
              </div>
            </form>

            {dishResult && (
              <div className="space-y-3">
                {[
                  { title: "Core ingredients", list: dishResult.coreItems },
                  { title: "Pantry staples (unchecked)", list: dishResult.pantryItems },
                ].map((section) => (
                  <div key={section.title} className="space-y-1.5">
                    <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--flyck-text-secondary)]">
                      {section.title}
                    </div>
                    {section.list.map((m) => {
                      const active = swappedSku[m.ingredientName] ?? m.primaryMatch;
                      return (
                        <div
                          key={m.ingredientName}
                          className="p-3 rounded-[12px] bg-[var(--flyck-studio)] flex flex-wrap items-center justify-between gap-2"
                        >
                          <label className="flex items-center gap-2.5 cursor-pointer">
                            <input
                              type="checkbox"
                              checked={!!checkedSkus[m.ingredientName]}
                              disabled={!active}
                              onChange={(e) =>
                                setCheckedSkus({ ...checkedSkus, [m.ingredientName]: e.target.checked })
                              }
                              className="accent-[var(--flyck-accent)]"
                            />
                            <div>
                              <div className="font-semibold text-[var(--flyck-text)]">
                                {m.ingredientName} ({m.quantityHint})
                              </div>
                              {active ? (
                                <div className="text-[11px] text-[var(--flyck-text-secondary)] tabular-nums">
                                  {active.name} • ₹{active.sellingPrice}
                                  {active.sponsored && " • Sponsored"}
                                </div>
                              ) : (
                                <div className="text-[11px] text-[var(--flyck-danger)]">
                                  Out of stock
                                </div>
                              )}
                            </div>
                          </label>
                          {m.sponsoredSwap && (
                            <button
                              type="button"
                              onClick={() =>
                                setSwappedSku((prev) => ({ ...prev, [m.ingredientName]: m.sponsoredSwap! }))
                              }
                              className="inline-flex items-center gap-1 px-2.5 py-1 rounded-full bg-[var(--flyck-surface)] border apple-hairline text-[11px] font-medium text-[var(--flyck-text)] cursor-pointer"
                            >
                              <ArrowLeftRight className="w-3 h-3" /> Swap (₹{m.sponsoredSwap.sellingPrice})
                            </button>
                          )}
                        </div>
                      );
                    })}
                  </div>
                ))}

                <button
                  type="button"
                  disabled={loading}
                  onClick={() => void addCheckedDishItems()}
                  className="w-full h-11 rounded-full apple-btn-primary font-semibold inline-flex items-center justify-center gap-2 cursor-pointer"
                >
                  <ShoppingBag className="w-4 h-4" /> Add selected to basket
                </button>
              </div>
            )}
          </div>
        ) : (
          <div className="space-y-4 text-xs">
            <form onSubmit={(e) => void runGoalOptimizer(e)} className="flex flex-col sm:flex-row gap-2">
              <input
                value={goalPrompt}
                onChange={(e) => setGoalPrompt(e.target.value)}
                placeholder="e.g. 3-day veg prep, 110g protein/day, under ₹650"
                className="input-field flex-1 h-10 px-3 rounded-[10px]"
              />
              <button
                type="submit"
                disabled={loading}
                className="h-10 px-5 rounded-full apple-btn-primary font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
              >
                {loading && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                Optimize
              </button>
            </form>

            {goalResult && (
              <div className="space-y-3">
                <div className="grid grid-cols-3 gap-2 tabular-nums">
                  <div className="p-3 rounded-[12px] bg-[var(--flyck-studio)]">
                    <div className="text-[var(--flyck-text-secondary)]">Protein/day</div>
                    <div className="text-base font-bold text-[var(--flyck-text)]">
                      {goalResult.dailyProteinAchievedGrams}g
                    </div>
                  </div>
                  <div className="p-3 rounded-[12px] bg-[var(--flyck-studio)]">
                    <div className="text-[var(--flyck-text-secondary)]">Total cost</div>
                    <div className="text-base font-bold text-[var(--flyck-text)]">
                      ₹{goalResult.totalCostInr}
                    </div>
                  </div>
                  <div className="p-3 rounded-[12px] bg-[var(--flyck-studio)]">
                    <div className="text-[var(--flyck-text-secondary)]">Budget left</div>
                    <div className="text-base font-bold text-[var(--flyck-accent-text)]">
                      ₹{goalResult.remainingBudgetInr}
                    </div>
                  </div>
                </div>

                <div className="divide-y apple-hairline">
                  {goalResult.selectedItems.map((i) => (
                    <div key={i.sku} className="py-2.5 flex items-center justify-between">
                      <div>
                        <div className="font-semibold text-[var(--flyck-text)]">
                          {i.packs} × {i.name}
                        </div>
                        <div className="text-[11px] text-[var(--flyck-text-secondary)] tabular-nums">
                          {i.unit} • +{i.totalProteinGrams}g protein
                        </div>
                      </div>
                      <div className="font-bold tabular-nums">₹{i.lineCost}</div>
                    </div>
                  ))}
                </div>

                <button
                  type="button"
                  disabled={loading || goalResult.selectedItems.length === 0}
                  onClick={() => void addGoalItems()}
                  className="w-full h-11 rounded-full apple-btn-primary font-semibold inline-flex items-center justify-center gap-2 cursor-pointer"
                >
                  <ShoppingBag className="w-4 h-4" /> Add plan to basket
                </button>
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}
