import axios from 'axios'
import { request } from '@/utils'

export default {
  getPermissionTree: () => request.get('/permission/tree'),
  getButtons: ({ parentId }) => request.get(`/permission/button/${parentId}`, { needTip: false }),
  getComponents: () => axios.get(`${import.meta.env.VITE_PUBLIC_PATH}components.json`),
  addPermission: data => request.post('/permission', data),
  savePermission: (id, data) => request.patch(`/permission/${id}`, data),
  sortPermissions: (parentId, ids) => request.patch('/permission/sort', { parentId, ids }),
  deletePermission: id => request.delete(`permission/${id}`),
}
