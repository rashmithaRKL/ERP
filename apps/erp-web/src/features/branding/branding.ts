export type WorkspaceAppearance = { accentColor: string | null; logo: string | null };

export const defaultAccent = '#d72638';
export const defaultAppearance: WorkspaceAppearance = { accentColor: null, logo: null };

export function accentForeground(hex: string) {
  const rgb = [1, 3, 5].map((offset) => parseInt(hex.slice(offset, offset + 2), 16) / 255);
  const linear = rgb.map((channel) =>
    channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4,
  );
  const luminance = 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2];
  return luminance > 0.179 ? '#000' : '#fff';
}
