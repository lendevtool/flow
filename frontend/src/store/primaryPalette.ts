import { generate } from '@arco-design/color'

// 文字与实心按钮复用主色。按相对亮度在同一色板内选取可读的色阶。
function luminance(hex: string) {
  const channels = [1, 3, 5].map((offset) => {
    const value = Number.parseInt(hex.slice(offset, offset + 2), 16) / 255
    return value <= 0.04045
      ? value / 12.92
      : ((value + 0.055) / 1.055) ** 2.4
  })
  return channels[0] * 0.2126 + channels[1] * 0.7152 + channels[2] * 0.0722
}

export function primaryPalette(color: string, dark: boolean) {
  const colors = generate(color, { list: true, dark })
  const shades = colors.slice(5).filter(value => dark
    ? luminance(value) >= 0.31
    : luminance(value) <= 0.17)
  const primary = shades[0] ?? colors[9]
  return { primary, hover: shades[1] ?? primary, pressed: shades[2] ?? primary }
}
