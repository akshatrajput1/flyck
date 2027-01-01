import { useState } from "react";
import { X, Loader2, ArrowLeftRight, ShoppingBag } from "lucide-react";
import { apiFetch, getErrorMessage } from "../../api/client";
import { useToast } from "../Toast";
import { CountUp, GenieDialog, Pressable, SegmentedTabs } from "../../motion";
import SkeletonFade from "../ui/SkeletonFade";
import ProductMedia from "../catalog/ProductMedia";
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

const FIELD = "input-field h-11 px-3 rounded-[12px] text-sm";

function PlanSkeleton() {
  return (
    <div className="space-y-2" aria-hidden="true">
      {[0, 1, 2].map((i) => (
        <div key={i} className="flex items-center gap-3 rounded-[12px] bg-[var(--surface-3)] p-3">
          <div className="h-12 w-12 shrink-0 rounded-[8px] bg-[var(--surface-2)]" />
          <div className="flex-1 space-y-2">
            <div className="h-3 w-2/3 rounded-full bg-[var(--surface-2)]" />
            <div className="h-3 w-1/3 rounded-full bg-[var(--surface-2)]" />
          </div>
        </div>
      ))}
    </div>
  );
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

  const planning = loading && (tab === "DISH" ? !dishResult : !goalResult);

  return (
    <GenieDialog
      open={open}
      onClose={onClose}
      label="Meal planner"
      className="fixed inset-x-0 bottom-0 md:static md:mx-auto md:w-[min(42rem,calc(100vw-2rem))]"
    >
      <div className="max-h-[90dvh] overflow-y-auto overscroll-contain rounded-t-[24px] bg-[var(--surface-1)] p-5 pb-[calc(1.25rem+env(safe-area-inset-bottom))] text-[var(--ink-primary)] shadow-[0_-1px_0_var(--border-subtle)] md:rounded-[24px] md:p-6">
        <div className="flex items-center gap-3">
          <div className="min-w-0 flex-1">
            <SegmentedTabs
              label="Planner mode"
              value={tab}
              fullWidth
              onChange={(id) => {
                setTab(id as "DISH" | "GOAL");
                setError("");
              }}
              tabs={[
                { id: "DISH", label: "Cook a dish" },
                { id: "GOAL", label: "Hit a goal" },
              ]}
            />
          </div>
          <Pressable
            onClick={onClose}
            aria-label="Close"
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-full bg-[var(--surface-3)] cursor-pointer"
          >
            <X className="h-4 w-4" />
          </Pressable>
        </div>

        <div className="mt-4 space-y-1">
          <h2 className="font-display text-xl font-bold text-balance">
            {tab === "DISH" ? "Tell us what you are cooking" : "Tell us what you are aiming for"}
          </h2>
          <p className="text-sm text-[var(--ink-secondary)]">
            {tab === "DISH"
              ? "We match each ingredient to what is in stock at your store."
              : "We pick packs that fit your protein target and budget."}
          </p>
        </div>

        {error && (
          <div
            role="alert"
            className="mt-4 rounded-[12px] bg-[var(--flyck-danger-soft)] p-3 text-xs font-medium text-[var(--flyck-danger)]"
          >
            {error}
          </div>
        )}

        {tab === "DISH" ? (
          <div className="mt-4 space-y-4">
            <form onSubmit={(e) => void runDishPlanner(e)} className="space-y-2.5">
              <div className="grid gap-2 sm:grid-cols-2">
                <input
                  value={dishPrompt}
                  onChange={(e) => setDishPrompt(e.target.value)}
                  aria-label="Dish name"
                  placeholder="Dish name, for example paneer sandwich"
                  className={FIELD}
                />
                <input
                  value={recipeUrl}
                  onChange={(e) => setRecipeUrl(e.target.value)}
                  aria-label="Recipe link"
                  placeholder="Or paste a recipe link"
                  className={FIELD}
                />
              </div>
              <div className="grid gap-2 sm:grid-cols-2">
                <select
                  value={diet}
                  onChange={(e) => setDiet(e.target.value)}
                  aria-label="Diet"
                  className={FIELD}
                >
                  <option value="ALL">All diets</option>
                  <option value="VEG">Vegetarian only</option>
                  <option value="EGG">Vegetarian and egg</option>
                </select>
                <input
                  value={excludeAllergen}
                  onChange={(e) => setExcludeAllergen(e.target.value)}
                  aria-label="Allergen to avoid"
                  placeholder="Allergen to avoid, for example peanuts"
                  className={FIELD}
                />
              </div>
              <Pressable
                type="submit"
                disabled={loading}
                className="flex h-11 w-full items-center justify-center gap-2 rounded-full bg-[var(--surface-3)] text-sm font-semibold text-[var(--ink-primary)] cursor-pointer disabled:opacity-60"
              >
                {loading && <Loader2 className="h-4 w-4 animate-spin" />}
                {dishResult ? "Plan again" : "Build my ingredient list"}
              </Pressable>
            </form>

            <SkeletonFade loading={planning} skeleton={<PlanSkeleton />}>
              {dishResult && (
                <div className="space-y-4">
                  {[
                    { title: "Core ingredients", list: dishResult.coreItems },
                    { title: "Pantry staples, unchecked", list: dishResult.pantryItems },
                  ].map((section) => (
                    <div key={section.title} className="space-y-2">
                      <h3 className="text-sm font-semibold text-[var(--ink-secondary)]">
                        {section.title}
                      </h3>
                      {section.list.map((m) => {
                        const active = swappedSku[m.ingredientName] ?? m.primaryMatch;
                        return (
                          <div
                            key={m.ingredientName}
                            className="flex items-center gap-3 rounded-[12px] bg-[var(--surface-3)] p-3"
                          >
                            <label className="flex min-h-[44px] min-w-0 flex-1 cursor-pointer items-center gap-3">
                              <input
                                type="checkbox"
                                checked={!!checkedSkus[m.ingredientName]}
                                disabled={!active}
                                onChange={(e) =>
                                  setCheckedSkus({ ...checkedSkus, [m.ingredientName]: e.target.checked })
                                }
                                className="h-5 w-5 shrink-0 accent-[var(--brand)]"
                              />
                              {active && (
                                <ProductMedia
                                  imageUrl={active.imageUrl}
                                  categorySlug={active.category}
                                  alt=""
                                  size={96}
                                  className="h-12 w-12 shrink-0 rounded-[8px]"
                                  imgClassName="p-1"
                                  iconSizeClass="w-5 h-5"
                                />
                              )}
                              <span className="min-w-0 flex-1">
                                <span className="block text-sm font-semibold">
                                  {m.ingredientName}{" "}
                                  <span className="font-normal text-[var(--ink-secondary)]">
                                    {m.quantityHint}
                                  </span>
                                </span>
                                {active ? (
                                  <span className="num-slashed block truncate text-xs text-[var(--ink-secondary)]">
                                    {active.name} • ₹{active.sellingPrice}
                                    {active.sponsored && " • Sponsored"}
                                  </span>
                                ) : (
                                  <span className="block text-xs text-[var(--flyck-danger)]">
                                    Out of stock
                                  </span>
                                )}
                              </span>
                            </label>
                            {m.sponsoredSwap && (
                              <Pressable
                                onClick={() =>
                                  setSwappedSku((prev) => ({
                                    ...prev,
                                    [m.ingredientName]: m.sponsoredSwap!,
                                  }))
                                }
                                className="num-slashed inline-flex min-h-[44px] shrink-0 items-center gap-1.5 rounded-full bg-[var(--surface-2)] px-3 text-xs font-medium cursor-pointer"
                              >
                                <ArrowLeftRight className="h-3.5 w-3.5" /> Swap ₹{m.sponsoredSwap.sellingPrice}
                              </Pressable>
                            )}
                          </div>
                        );
                      })}
                    </div>
                  ))}

                  <Pressable
                    disabled={loading}
                    onClick={() => void addCheckedDishItems()}
                    className="apple-btn-primary flex h-12 w-full items-center justify-center gap-2 rounded-full text-sm font-bold cursor-pointer disabled:opacity-60"
                  >
                    <ShoppingBag className="h-4 w-4" /> Add selected to Bag
                  </Pressable>
                </div>
              )}
            </SkeletonFade>
          </div>
        ) : (
          <div className="mt-4 space-y-4">
            <form onSubmit={(e) => void runGoalOptimizer(e)} className="space-y-2.5">
              <input
                value={goalPrompt}
                onChange={(e) => setGoalPrompt(e.target.value)}
                aria-label="Your goal"
                placeholder="For example, 3-day veg prep, 110g protein a day, under ₹650"
                className={`${FIELD} w-full`}
              />
              <Pressable
                type="submit"
                disabled={loading}
                className="flex h-11 w-full items-center justify-center gap-2 rounded-full bg-[var(--surface-3)] text-sm font-semibold text-[var(--ink-primary)] cursor-pointer disabled:opacity-60"
              >
                {loading && <Loader2 className="h-4 w-4 animate-spin" />}
                {goalResult ? "Plan again" : "Build my plan"}
              </Pressable>
            </form>

            <SkeletonFade loading={planning} skeleton={<PlanSkeleton />}>
              {goalResult && (
                <div className="space-y-4">
                  <dl className="grid grid-cols-3 gap-2">
                    <div className="rounded-[12px] bg-[var(--surface-3)] p-3">
                      <dt className="text-xs text-[var(--ink-secondary)]">Protein a day</dt>
                      <dd className="num-slashed text-base font-bold">
                        <CountUp value={goalResult.dailyProteinAchievedGrams} />g
                      </dd>
                    </div>
                    <div className="rounded-[12px] bg-[var(--surface-3)] p-3">
                      <dt className="text-xs text-[var(--ink-secondary)]">Total</dt>
                      <dd className="num-slashed text-base font-bold">
                        <CountUp value={goalResult.totalCostInr} kind="inr" />
                      </dd>
                    </div>
                    <div className="rounded-[12px] bg-[var(--surface-3)] p-3">
                      <dt className="text-xs text-[var(--ink-secondary)]">Budget left</dt>
                      <dd className="num-slashed text-base font-bold text-[var(--flyck-accent-text)]">
                        <CountUp value={goalResult.remainingBudgetInr} kind="inr" />
                      </dd>
                    </div>
                  </dl>

                  <ul className="space-y-2">
                    {goalResult.selectedItems.map((i) => (
                      <li
                        key={i.sku}
                        className="flex items-center gap-3 rounded-[12px] bg-[var(--surface-3)] p-3"
                      >
                        <ProductMedia
                          imageUrl={i.imageUrl}
                          alt=""
                          size={96}
                          className="h-12 w-12 shrink-0 rounded-[8px]"
                          imgClassName="p-1"
                          iconSizeClass="w-5 h-5"
                        />
                        <div className="min-w-0 flex-1">
                          <div className="truncate text-sm font-semibold">
                            <span className="num-slashed">{i.packs}</span> × {i.name}
                          </div>
                          <div className="num-slashed truncate text-xs text-[var(--ink-secondary)]">
                            {i.unit} • {i.totalProteinGrams}g protein
                          </div>
                        </div>
                        <div className="num-slashed shrink-0 text-sm font-bold">₹{i.lineCost}</div>
                      </li>
                    ))}
                  </ul>

                  <Pressable
                    disabled={loading || goalResult.selectedItems.length === 0}
                    onClick={() => void addGoalItems()}
                    className="apple-btn-primary flex h-12 w-full items-center justify-center gap-2 rounded-full text-sm font-bold cursor-pointer disabled:opacity-60"
                  >
                    <ShoppingBag className="h-4 w-4" /> Add plan to Bag
                  </Pressable>
                </div>
              )}
            </SkeletonFade>
          </div>
        )}
      </div>
    </GenieDialog>
  );
}
