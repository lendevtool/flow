import { cloneDeep } from 'lodash-es'
import api from '@/api'
import { basePermissions } from '@/settings'

export async function getUserInfo(handlesAuth = false) {
  const res = await api.getUser(handlesAuth)
  if (res?.data?.id == null)
    throw new TypeError('Invalid user response')
  const { id, username, nameEn, profile, roles, currentRole, loginMethod, appearance } = res.data || {}
  return {
    id,
    username,
    nameEn,
    loginMethod,
    avatar: profile?.avatar,
    nickName: profile?.nickName,
    gender: profile?.gender,
    address: profile?.address,
    email: profile?.email,
    roles,
    currentRole,
    appearance,
  }
}

export async function getPermissions() {
  const { data } = await api.getRolePermissions()
  if (!Array.isArray(data))
    throw new TypeError('Invalid permission tree')
  return {
    menus: cloneDeep(basePermissions).concat(data),
    empty: !data.some(item => item.type === 'MENU' && item.enable),
  }
}
