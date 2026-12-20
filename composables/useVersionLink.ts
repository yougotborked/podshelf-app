/**
 * Where tapping the app version in the drawer should go on GitHub.
 *
 * A release build is named exactly after its tag (`0.15.2` from `v0.15.2`), so it opens that
 * release's notes. A build between releases (`0.15.2-dev.4`) has no tag of its own, so it opens
 * the commit it was built from, when the build recorded one. Anything else - an untagged checkout,
 * a source archive - opens the release list rather than a page that 404s.
 */
export const PODSHELF_REPO_URL = 'https://github.com/yougotborked/podshelf-app'

const RELEASE_VERSION = /^\d+\.\d+\.\d+$/
const COMMIT_SHA = /^[0-9a-f]{7,40}$/

export function versionLink(version: string, commit: string | undefined, repoUrl: string = PODSHELF_REPO_URL): string {
  const name = version.trim()
  if (RELEASE_VERSION.test(name)) return `${repoUrl}/releases/tag/v${name}`
  const sha = commit?.trim().toLowerCase() ?? ''
  if (COMMIT_SHA.test(sha)) return `${repoUrl}/commit/${sha}`
  return `${repoUrl}/releases`
}
