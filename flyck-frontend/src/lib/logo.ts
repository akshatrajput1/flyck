/**
 * Optical logo balance: a wide mark set to the same height as a square one looks bigger.
 * Sizing every mark to the same visual area (height = sqrt(area / aspectRatio)) keeps them
 * balanced whatever their proportions.
 */
export function opticalLogoSize(aspectRatio: number, targetArea: number): { width: number; height: number } {
  const ratio = aspectRatio > 0 ? aspectRatio : 1;
  const height = Math.sqrt(targetArea / ratio);
  return { width: Math.round(height * ratio * 10) / 10, height: Math.round(height * 10) / 10 };
}
