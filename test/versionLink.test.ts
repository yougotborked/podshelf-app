import { describe, expect, it } from 'vitest'
import { PODSHELF_REPO_URL, versionLink } from '../composables/useVersionLink'

describe('versionLink', () => {
  it('opens the release notes for a release build', () => {
    expect(versionLink('0.15.2', 'd3c6d45')).toBe(`${PODSHELF_REPO_URL}/releases/tag/v0.15.2`)
  })

  it('opens the commit for a build between releases', () => {
    expect(versionLink('0.15.2-dev.4', 'D3C6D45E92EB')).toBe(`${PODSHELF_REPO_URL}/commit/d3c6d45e92eb`)
  })

  it('falls back to the release list when a dev build recorded no commit', () => {
    expect(versionLink('0.15.2-dev.4', '')).toBe(`${PODSHELF_REPO_URL}/releases`)
    expect(versionLink('0.15.2-dev.4', undefined)).toBe(`${PODSHELF_REPO_URL}/releases`)
  })

  it('never builds a link from something that is not a commit id', () => {
    expect(versionLink('0.0.0-untagged', 'not a sha')).toBe(`${PODSHELF_REPO_URL}/releases`)
  })
})
