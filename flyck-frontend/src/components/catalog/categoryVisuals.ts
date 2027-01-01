import {
  Apple,
  Baby,
  Bone,
  Brush,
  Candy,
  Carrot,
  ChefHat,
  Coffee,
  Cookie,
  CupSoda,
  Croissant,
  Droplets,
  Drumstick,
  Egg,
  Flame,
  HeartPulse,
  LampDesk,
  Layers,
  Leaf,
  Milk,
  Package,
  PawPrint,
  Pill,
  Salad,
  Scroll,
  ShowerHead,
  Snowflake,
  Soup,
  Sparkles,
  SprayCan,
  Wheat,
  WashingMachine,
  type LucideIcon,
} from "lucide-react";

/** Four low-chroma earthy tints, defined in styles/tokens.css. Ink is always forest pine. */
export const TINT_CLASSES = [
  "bg-[var(--tint-sage)]",
  "bg-[var(--tint-oat)]",
  "bg-[var(--tint-clay)]",
  "bg-[var(--tint-stone)]",
] as const;

export function tintClass(index: number): string {
  return TINT_CLASSES[((index % TINT_CLASSES.length) + TINT_CLASSES.length) % TINT_CLASSES.length];
}

/** Stable tint for a string, so a given category or product always gets the same backdrop. */
export function tintClassFor(key: string): string {
  let hash = 0;
  for (let i = 0; i < key.length; i += 1) hash = (hash * 31 + key.charCodeAt(i)) | 0;
  return tintClass(Math.abs(hash));
}

type Rule = readonly [keywords: readonly string[], icon: LucideIcon];

/** First match wins, so the most specific words come first. */
const RULES: readonly Rule[] = [
  [["tissue", "toilet-roll", "napkin", "paper-towel", "kitchen-roll"], Scroll],
  [["scrub", "sponge", "scouring", "mop", "brush", "broom"], Brush],
  [["dishwash", "dish-wash", "liquid-soap", "hand-wash", "handwash", "soap", "shampoo", "body-wash"], Droplets],
  [["detergent", "laundry", "fabric"], WashingMachine],
  [["toilet", "floor-clean", "bathroom", "shower"], ShowerHead],
  [["sanitizer", "air-freshener", "disinfect", "spray"], SprayCan],
  [["cleaning"], Sparkles],
  [["baby", "diaper"], Baby],
  [["pet", "dog", "cat-food"], PawPrint],
  [["bone"], Bone],
  [["pharma", "wellness", "medicine", "vitamin"], Pill],
  [["personal-care", "grooming", "skin", "beauty"], HeartPulse],
  [["egg"], Egg],
  [["milk", "dairy", "curd", "paneer", "butter", "cheese", "yogurt"], Milk],
  [["bread", "bakery", "bun", "pav", "cake"], Croissant],
  [["biscuit", "cookie", "munchies", "chips", "namkeen", "snack"], Cookie],
  [["sweet", "chocolate", "candy", "dessert"], Candy],
  [["ice-cream", "frozen"], Snowflake],
  [["cold-drink", "juice", "soda", "beverage", "energy-drink"], CupSoda],
  [["tea", "coffee"], Coffee],
  [["instant", "noodle", "soup", "ready-to-eat", "pasta"], Soup],
  [["sauce", "spread", "ketchup", "jam", "pickle"], ChefHat],
  [["masala", "spice", "oil", "ghee"], Flame],
  [["atta", "rice", "dal", "flour", "grain", "pantry", "staple"], Wheat],
  [["chicken", "meat", "mutton"], Drumstick],
  [["fish", "seafood"], Drumstick],
  [["vegetable", "veggie"], Carrot],
  [["fruit"], Apple],
  [["organic", "healthy", "breakfast", "cereal", "oats"], Salad],
  [["herb", "leafy", "green"], Leaf],
  [["home", "office", "stationery"], LampDesk],
  [["kitchen", "utensil"], Layers],
];

/** Icon for a category, subcategory or product name (any mix of them, lower-cased and dashed). */
export function iconFor(...keys: Array<string | null | undefined>): LucideIcon {
  const haystack = keys
    .filter(Boolean)
    .join(" ")
    .toLowerCase()
    .replace(/&/g, " ")
    .replace(/\s+/g, "-");
  for (const [keywords, icon] of RULES) {
    if (keywords.some((word) => haystack.includes(word))) return icon;
  }
  return Package;
}
