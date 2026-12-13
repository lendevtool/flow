import { request } from '@/utils'

export default {
  create: data => request.post('/user', data),
  read: (params = {}) => request.get('/user', { params, needTip: false }),
  update: data => request.patch(`/user/${data.id}`, data),
  delete: id => request.delete(`/user/${id}`),
  resetPwd: id => request.patch(`/user/password/reset/${id}`),

  getAllRoles: () => request.get('/role?enable=1'),
}
