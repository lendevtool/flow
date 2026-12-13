import { resourceLabel } from '@/i18n/navigation'
import { externalNavigationTarget, internalNavigationPath } from '@/utils/navigationTarget'

interface MenuNode {
  key: string
  path?: string
  originPath?: string
  children?: MenuNode[]
}
interface Resource {
  name: string
  nameEn?: string
  code: string
  type: string
  enable: boolean
  show: boolean
}

export interface Entry {
  code: string
  title: string
  aliases: string[]
  ancestors: string[]
  parentNames: string[]
  path?: string
  external?: ReturnType<typeof externalNavigationTarget>
}

export function menuIndex(menus: MenuNode[], resources: ReadonlyMap<string, Resource>, registered: (name: string, path: string) => boolean) {
  const result = new Map<string, Entry>()
  function visit(nodes: MenuNode[], ancestors: string[], parentNames: string[]) {
    for (const node of nodes) {
      const item = resources.get(node.key)
      if (!item?.show || !item.enable || item.type !== 'MENU')
        continue
      const title = resourceLabel(item)
      const aliases = [item.code, item.name, item.nameEn || '']
      const path = internalNavigationPath(node.path)
      const external = externalNavigationTarget(node.originPath)
      if ((!node.originPath || external) && (external?.kind === 'contact'
        || (path && !/\/:|\*/.test(path) && registered(node.key, path)))) {
        result.set(node.key, {
          code: node.key,
          title,
          aliases,
          ancestors,
          parentNames,
          path,
          external,
        })
      }
      if (node.children) {
        visit(node.children, [...ancestors, title], [
          ...parentNames,
          title,
          ...aliases,
        ])
      }
    }
  }
  visit(menus, [], [])
  return result
}

function normal(text: string) {
  return text.normalize('NFKC').trim().toLowerCase()
}

export function searchMenu(entries: Map<string, Entry>, input: string, priority: string[]) {
  const text = normal(input)
  if (!text) {
    return [
      ...new Set([
        ...priority,
        ...entries.keys(),
      ]),
    ].flatMap(code => entries.get(code) ?? [])
  }
  const words = text.split(/\s+/)
  return [
    ...entries.values(),
  ].flatMap((entry) => {
    const title = normal(entry.title)
    const matches = words.map((word) => {
      if (title === word)
        return 0
      if (title.startsWith(word))
        return 1
      if (title.includes(word))
        return 2
      if (entry.aliases.some(alias => normal(alias).includes(word)))
        return 3
      if (entry.parentNames.some(alias => normal(alias).includes(word)))
        return 4
      return Infinity
    })
    const rank = title === text
      ? -1
      : Math.max(...matches)
    return Number.isFinite(rank)
      ? [
          { rank, entry },
        ]
      : []
  }).sort((a, b) => a.rank - b.rank).map(match => match.entry)
}
