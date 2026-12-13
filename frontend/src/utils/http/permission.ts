// 仅用于由表单内联展示拒绝原因并提供重查入口的请求。
export const inlineDenied = {
  silentCodes: [403, 11003],
  headers: {},
}

export function permissionDenied(error: unknown): boolean {
  return !!error && typeof error === 'object' && 'code' in error
    && typeof error.code === 'number' && inlineDenied.silentCodes.includes(error.code)
}

interface Permission {
  enable: boolean
  type: string
  code: string
  children?: Permission[]
}

/** 只认可启用的菜单及其直属按钮。 */
export function hasSubmitPermission(tree: Permission[], menu: string, action: string): boolean {
  return tree.some((item) => {
    if (item.enable !== true || item.type !== 'MENU' || !Array.isArray(item.children))
      return false
    if (item.code === menu)
      return item.children.some(child => child.type === 'BUTTON' && child.enable === true && child.code === action)
    return hasSubmitPermission(item.children, menu, action)
  })
}
