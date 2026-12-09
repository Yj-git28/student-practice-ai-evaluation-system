import request from './request'

export function getTeacherOverview() {
  return request.get('/stats/teacher/overview')
}

export function getTeacherStudentSubmits() {
  return request.get('/stats/teacher/student-submits')
}

export function getAdminOverview() {
  return request.get('/stats/admin/overview')
}

export function getAdminStudentSubmits() {
  return request.get('/stats/admin/student-submits')
}

export function getAdminFailedApis() {
  return request.get('/stats/admin/failed-apis')
}

export default {
  getTeacherOverview,
  getTeacherStudentSubmits,
  getAdminOverview,
  getAdminStudentSubmits,
  getAdminFailedApis
}
