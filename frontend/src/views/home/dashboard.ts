import messages from '@/api/in-app-messages/api'
import { useAsyncResource } from '@/composables/useAsyncResource'
import todos from '../workbench/api'
import { calendarPlacement, formatBusinessToday } from '../workbench/model'
import workflow from '../workbench/workflow/api'

export interface Access {
  todo: boolean
  calendar: boolean
  workflow: boolean
  notifications: boolean
}

export function useDashboard() {
  let active = 0
  const waiting: (() => void)[] = []
  function section<T>(load: (signal: AbortSignal) => Promise<T>) {
    return useAsyncResource<void, T>({
      keyOf: () => 'home',
      isEmpty: () => false,
      async load(_, signal) {
        if (active >= 3)
          await new Promise<void>(resolve => waiting.push(resolve))
        else
          active++
        try {
          signal.throwIfAborted()
          return await load(signal)
        }
        finally {
          const next = waiting.shift()
          if (next)
            next()
          else
            active--
        }
      },
    })
  }
  const list = (status?: 'TODAY' | 'OVERDUE') => section(async signal =>
    (await todos.list({
      scope: 'mine',
      page: 1,
      size: status ? 1 : 5,
      status,
    }, signal)).data)
  const resources = {
    mine: list(),
    flows: section(async signal => (await workflow.list({ scope: 'STARTED', pageNo: 1, pageSize: 5 }, signal)).data),
    today: list('TODAY'),
    overdue: list('OVERDUE'),
    schedule: section(async (signal) => {
      const today = formatBusinessToday()
      const { data } = await todos.calendar({
        scope: 'mine',
        fromDate: today,
        toDate: today,
        includeCompleted: false,
      }, signal)
      return data.filter(item => calendarPlacement(item, [today])).slice(0, 5)
    }),
    messages: section(async signal => (await messages.list({ pageSize: 5 }, signal)).data.items),
  }
  function reset() {
    Object.values(resources).forEach(resource => resource.reset())
  }
  function refresh(access: Access, todoOnly = false) {
    const { mine, flows, today, overdue, schedule, messages } = resources
    return Promise.all([
      access.todo && mine.run(),
      !todoOnly && access.workflow && flows.run(),
      access.todo && today.run(),
      access.todo && overdue.run(),
      access.calendar && schedule.run(),
      !todoOnly && access.notifications && messages.run(),
    ])
  }
  return { resources, reset, refresh }
}
