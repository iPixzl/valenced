import { callNativeMethod } from '@valenced/modules/native'
import { useSyncExternalStore } from 'react'

/**
 * Valenced updates Discord by itself: it downloads the new version, adds Valenced to it and
 * installs it, all inside Discord. This is the settings' view of it.
 */

export interface UpdaterState {
    error?: string
    installed?: string
    installedName?: string
    supportedName?: string
    channel?: string
    channels?: string[]
    channelLabels?: string[]
    checkEvery?: string
    checkEveryValues?: string[]
    checkEveryLabels?: string[]
    popup?: boolean
    skipped?: string
    /** Why updating can't start, or `needs-install-permission`. */
    notReady?: string
    updating?: boolean
    /** Android is installing the update, which ends with Discord closing. */
    installing?: boolean
    updatingTo?: string
    step?: string
    fraction?: number
    failedTo?: string
    failure?: string
    /** Downloaded and patched, waiting for Discord to restart. */
    ready?: string
    readyName?: string
}

export interface UpdateCheck {
    error?: string
    installed?: string
    installedName?: string
    latest?: string
    latestName?: string
    available?: boolean
    skipped?: boolean
}

async function callJson<T>(
    name:
        | 'valenced.updater.state'
        | 'valenced.updater.check'
        | 'valenced.updater.set',
    args: [] | [string],
): Promise<T> {
    try {
        return JSON.parse(await callNativeMethod(name, args as any)) as T
    } catch (e) {
        return { error: String(e) } as T
    }
}

let sState: UpdaterState | null = null
let sCheck: UpdateCheck | null = null
let sChecking = false
let sPoll: ReturnType<typeof setInterval> | undefined
const sListeners = new Set<() => void>()

function emit() {
    for (const listener of sListeners) listener()
}

function subscribe(listener: () => void) {
    sListeners.add(listener)
    return () => {
        sListeners.delete(listener)
    }
}

/** While an update runs, follows its progress. */
function followProgress() {
    if (sState?.updating && !sPoll) {
        sPoll = setInterval(refreshState, 700)
    } else if (!sState?.updating && sPoll) {
        clearInterval(sPoll)
        sPoll = undefined
    }
}

let sOnReady: ((state: UpdaterState) => void) | undefined

/** Called when an update that ran while Discord was open is ready to install. */
export function setReadyHandler(handler: (state: UpdaterState) => void) {
    sOnReady = handler
}

export async function refreshState() {
    // Only a download and patch that just finished asks; an install that didn't go through doesn't
    const wasPatching = sState?.updating && !sState.installing
    sState = await callJson<UpdaterState>('valenced.updater.state', [])
    followProgress()
    emit()
    if (wasPatching && !sState.updating && sState.ready) sOnReady?.(sState)
    return sState
}

export async function checkForUpdate() {
    sChecking = true
    emit()
    try {
        sCheck = await callJson<UpdateCheck>('valenced.updater.check', [])
    } finally {
        sChecking = false
        emit()
    }
    return sCheck
}

export async function setUpdaterSettings(
    settings: Partial<
        Record<'channel' | 'checkEvery' | 'skipped', string> &
            Record<'popup', boolean>
    >,
) {
    const state = await callJson<UpdaterState>('valenced.updater.set', [
        JSON.stringify(settings),
    ])
    if (!state.error) sState = state
    emit()
    // The channel decides which version is offered
    if ('channel' in settings || 'skipped' in settings) checkForUpdate()
    return state
}

/** Starts updating to [versionCode]. Resolves to why it couldn't start, or null. */
export async function startUpdate(versionCode: string) {
    const problem = await callNativeMethod('valenced.updater.start', [
        versionCode,
    ]).catch(e => String(e))
    await refreshState()
    return problem || null
}

/** Installs the ready update, which restarts Discord. Resolves to why it couldn't, or null. */
export async function installUpdate() {
    const problem = await callNativeMethod('valenced.updater.install', []).catch(
        e => String(e),
    )
    await refreshState()
    return problem || null
}

/** What the updater did, oldest first. */
export function readUpdaterLog() {
    return callNativeMethod('valenced.updater.log', []).catch(e => String(e))
}

export function openInstallPermission() {
    return callNativeMethod('valenced.updater.allowInstalls', []).catch(
        () => false,
    )
}

/** The version the notification's Update button asked for when it opened Discord, if any. */
export function takeLaunchRequest() {
    return callNativeMethod('valenced.updater.launchRequest', []).catch(
        () => '',
    )
}

export function useUpdaterState() {
    return useSyncExternalStore(subscribe, () => sState)
}

export function useUpdateCheck() {
    return useSyncExternalStore(subscribe, () => sCheck)
}

export function useIsChecking() {
    return useSyncExternalStore(subscribe, () => sChecking)
}

export function labelOf(
    values: string[] | undefined,
    labels: string[] | undefined,
    value: string | undefined,
) {
    const index = values?.indexOf(value ?? '') ?? -1
    return index >= 0 ? (labels?.[index] ?? value) : value
}

declare module '@valenced/modules/native' {
    interface NativeMethods {
        'valenced.updater.state': [[], string]
        'valenced.updater.check': [[], string]
        'valenced.updater.set': [[json: string], string]
        'valenced.updater.start': [[versionCode: string], string]
        'valenced.updater.install': [[], string]
        'valenced.updater.log': [[], string]
        'valenced.updater.allowInstalls': [[], boolean]
        'valenced.updater.launchRequest': [[], string]
    }
}
