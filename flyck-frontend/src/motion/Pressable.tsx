import { motion, type HTMLMotionProps } from "motion/react";
import { dur, ease, PRESS_SCALE, spring } from "./tokens";

/**
 * A button that shrinks to 0.96 on press (90 ms, ease-out) and springs back (snap).
 * Skipped automatically when the user prefers reduced motion (see MotionConfig in main.tsx).
 */
export default function Pressable({
  type = "button",
  disabled,
  ...rest
}: HTMLMotionProps<"button">) {
  return (
    <motion.button
      type={type}
      disabled={disabled}
      whileTap={
        disabled
          ? undefined
          : { scale: PRESS_SCALE, transition: { duration: dur.press, ease: ease.out } }
      }
      transition={spring.snap}
      {...rest}
    />
  );
}
