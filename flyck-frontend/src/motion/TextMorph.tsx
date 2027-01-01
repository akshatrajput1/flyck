import { useMemo } from "react";
import { AnimatePresence, motion } from "motion/react";
import { dur, ease, spring } from "./tokens";

interface TextMorphProps {
  text: string;
  className?: string;
}

/**
 * Morphs one string into another. Letters that exist in both strings keep their identity
 * (keyed by character and occurrence), so they slide to their new position; new letters
 * rise in and removed letters fade out. Good for short labels such as "Add" to "Added".
 */
export default function TextMorph({ text, className = "" }: TextMorphProps) {
  const chars = useMemo(() => {
    const seen = new Map<string, number>();
    return Array.from(text).map((char) => {
      const count = seen.get(char) ?? 0;
      seen.set(char, count + 1);
      return { char, key: `${char}-${count}` };
    });
  }, [text]);

  return (
    <span className={`relative inline-flex whitespace-pre ${className}`}>
      <span className="sr-only">{text}</span>
      <span aria-hidden="true" className="inline-flex whitespace-pre">
        <AnimatePresence mode="popLayout" initial={false}>
          {chars.map(({ char, key }) => (
            <motion.span
              key={key}
              layout="position"
              className="inline-block"
              initial={{ opacity: 0, y: 6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -6, transition: { duration: dur.fast, ease: ease.out } }}
              transition={spring.snap}
            >
              {char === " " ? "\u00A0" : char}
            </motion.span>
          ))}
        </AnimatePresence>
      </span>
    </span>
  );
}
