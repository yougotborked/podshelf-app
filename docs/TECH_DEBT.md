# Tech debt ledger

Every deliberate compromise that is waiting on something else, with the condition that clears
it. The point is that a workaround taken to unblock an afternoon does not quietly become
permanent: if it is here, it has an exit.

Entries are removed, not ticked off — the git history keeps the record.

## Open

### `tar` is forced to 8.x under two packages that declare 7.x

**Where** `package.json` `overrides.tar`

`@capacitor/cli` (`tar ^7.5.3`) and `@mapbox/node-pre-gyp` (`tar ^7.4.0`, reached through Nuxt's file
tracer) both declare tar 7, and node-tar 7 carries about twenty advisories whose fixes landed only in
8.0. The override puts 8.1.5 or newer under both (8.1.4 and 8.1.5 fixed two more stream-handling advisories).

It is safe here because of what each one calls: only `extract({ file, cwd })`, which tar 8 keeps. Capacitor
extracts template tarballs bundled inside itself (`cap add`, not `cap sync`), and node-pre-gyp extracts
prebuilt binaries only from `install`, which never runs under `npm ci --ignore-scripts`. Neither extracts
anything an attacker supplies, so the advisories were not reachable in the first place; the override exists
to stop the alerts and to not sit on a known-vulnerable parser. A round trip of `tar.create` then
`tar.extract` through each package's own resolution was checked by hand, and `cap sync` is exercised by CI.

Not verified: the other tar code paths in either package (`cap migrate`, a `node-pre-gyp install`),
because nothing here runs them. If one starts to, test it first. tar 8 also requires Node 22 or newer.

**Clears when** `@capacitor/cli` and `@mapbox/node-pre-gyp` both declare tar 8 themselves; delete the
override then.

### `node-forge` and `ws` are floored by overrides

**Where** `package.json` `overrides.node-forge`, `overrides.ws`

`listhen` (Nuxt's dev server, so build-time only) pins node-forge 1.4.x, and `socket.io-client` ->
`engine.io-client` reaches `ws` 8.21 in the shipped web bundle's dependency tree. Both had advisories
fixed one minor later (node-forge 1.5.0, ws 8.23.0: an unbounded pong-response memory DoS). The overrides
are a floor, not a pin, so a newer release is still picked up.

**Clears when** `listhen` and `engine.io-client` declare those ranges themselves; delete the overrides
then.

### `webpack` is forced to 5 under `@teckel/vue-pdf`'s loaders

**Where** `package.json` `overrides.webpack`

`@teckel/vue-pdf` depends on `raw-loader` and `worker-loader`, whose webpack peer npm installs. It was
resolving to webpack 4, which brought `elliptic`, `braces` 2, `micromatch` 3, `serialize-javascript` 4 and
`terser` 4 with it, none of which has a fix reachable from that tree. Nothing here runs webpack (the app
is built by Vite, and the generated web bundle was the same with either major), so the override moves the
unused peer to 5 and those packages drop out.

`worker-loader` 2.0.0 declares only webpack 3 or 4. That would matter to a webpack build, which this is not.

**Clears when** `@teckel/vue-pdf` is replaced (which also clears GHSA-wgrm-67xf-hhpq on its `pdfjs-dist`
2.7); delete the override then.

### Updating the watch app over an older sideload can fail on the signing key

**Where** `android/wear/build.gradle`

A debug build of the watch app signed with a different key than the one already installed cannot
update it: Android refuses with *"signatures do not match newer version"*. The remedy is to
uninstall the watch app and install again, which also clears its cached queue and downloads.

The module now pins its debug signing to the repository's `debug.keystore`, so builds from here
on are stable. Before that it used AGP's default at `~/.android/debug.keystore`, which CI
happened to overwrite with the repository's copy — an implicit arrangement that could produce a
differently signed APK depending on what that file held when the build ran.

Any watch carrying a build from before the pin may need the one-time uninstall.

**Clears when** the watch app ships through Play, which signs every build with the upload key.

### The watch's queue still arrives from one screen

**Where** `components/bookshelf/PodcastCatchUpFeed.vue`

The *session* is now published from the app layout on startup, so the watch always knows which
server it is talking to and can tell "the phone has never reached me" from "there is nothing to
play". The *queue* is still published by the one component that resolves it.

In practice that component is the landing screen for a podcast library, so opening the app
normally publishes. A user whose current library is a book library never renders it, and their
watch keeps whatever queue it last had — which is better than being wiped, and still not fresh.

Moving it means the resolved queue living somewhere a store can publish from, rather than being
a computed property of one component. That is a real refactor across two working surfaces (the
feed and minimal mode, which resolves the same queue independently), and the gap it closes is
narrow, so it is recorded rather than done.

**Clears when** the queue resolution moves into a store both surfaces read from.

### `android.r8.proguardAndroidTxt.disallowed=false`

**Where** `android/gradle.properties`

AGP 9 turned `getDefaultProguardFile('proguard-android.txt')` from a no-op into a hard error,
because that file carries `-dontoptimize`. Our own modules use the `-optimize` variant; the
flag exists for plugin build files under `node_modules/`, which are not ours to edit.

Capacitor 8 cleared almost all of it. This was a dozen plugin build files; it is now **exactly
one**, and not an official plugin:

```
node_modules/@capacitor-community/volume-buttons/android/build.gradle
```

Verified rather than assumed — removing the line and building fails on that file and nothing
else. Note this corrects the entry that used to live here, which blamed
`@webnativellc/capacitor-filesharer`. Filesharer is gone now and the flag was still needed, so
it was either never the only caller or never a caller at all.

It changes nothing for Podshelf's own shrinking: `:app` and `:wear` minify their release builds
with `proguard-android-optimize.txt`, which the check never objected to. The flag only keeps the
volume-buttons build file evaluable.

**Clears when** volume-buttons ships a build file that does not call the removed default, or
its uses are replaced — a far smaller job than when a dozen plugins needed it.

### Local network access is asked for at startup, not when it is needed

**Where** `android/app/src/main/java/com/audiobookshelf/app/MainActivity.kt`

`ACCESS_LOCAL_NETWORK` is requested in the startup batch alongside audio and notifications,
rather than at the moment the app first tries to reach a server on the LAN. That shows the
prompt to someone whose server is only ever reachable over the internet and who will never
need it.

It is where it is because a denial is not recoverable in place: without the permission a
connection to a private address does not fail, it times out after six seconds, and the connect
screen has no way to tell that apart from a server that is genuinely down. Asking later would
mean asking after a confusing failure.

**Clears when** the connect flow can resolve the server address off the main thread, notice
that it landed on a private address, and ask then — with a line of explanation attached to the
attempt that needs it.

### The watch waits for Wi-Fi rather than offering to find one

**Where** `android/wear/src/main/java/com/podshelf/wear/download/HighBandwidthNetwork.kt`

When no Wi-Fi turns up within the timeout, the download pass gives up and lets WorkManager try
again later. The user is told nothing. Google's guidance is to explain that the feature needs
Wi-Fi and offer a way into the watch's Wi-Fi settings
(`com.google.android.clockwork.settings.connectivity.wifi.ADD_NETWORK_SETTINGS`, which needs
`CHANGE_WIFI_STATE`).

Right now a watch that has never been on Wi-Fi will simply never download, and the queue rows
will say "Waiting for Wi-Fi" indefinitely with no way to act on it.

**Clears when** the watch UI can tell the difference between "downloading shortly" and "this
watch has no Wi-Fi to use", and offers the settings shortcut for the second.

### The watch's idea of the phone's position can be half a minute stale

**Where** `queueNeedsPublishing` in `android/wear-sync/.../WearSync.kt`

The watch decides whether to report its own listening by comparing its record against
`progressUpdatedAtMs` — the timestamp the phone last published. That timestamp rides along with
the position threshold rather than being compared itself, because it moves on every progress
tick and comparing it would wake the watch's radio every few seconds of playback.

So the baseline can be up to one threshold of playback out of date. For that to cause harm, both
devices have to be playing the *same* episode inside the same thirty-second window, and the
watch's write then lands on top of a slightly newer phone position. Two devices playing one
episode at once is already undefined, so this is an edge of an edge — but it is real, and it is
the price of not waking the watch constantly.

**Clears when** the phone also publishes on playback *stopping* — a rare, cheap event — which
would bound the staleness to "since you stopped".

### The Kotlin package is still `com.audiobookshelf.app`

**Where** `android/app/`

Deliberate, and documented in `CLAUDE.md`: nothing outside the build sees it, and renaming a
hundred source files is a large risky diff for no visible gain. Listed here only so nobody
mistakes it for an oversight.

**Clears when** there is an unrelated reason to touch every file in the module anyway.
