import TableRowAssetIcon from '@valenced/components/TableRowAssetIcon'
import { callNativeMethod } from '@valenced/modules/native'
import { useEffect, useSyncExternalStore } from 'react'
import { Setting } from '../constants'
import type { SettingsItem } from '@valenced/discord/modules/settings'

/** `valenced`, `discord`, or `unavailable` when Discord wasn't patched with the Valenced icon. */
type AppIcon = 'valenced' | 'discord' | 'unavailable'

let sIcon: AppIcon | null = null
const sListeners = new Set<() => void>()

function subscribe(listener: () => void) {
    sListeners.add(listener)
    return () => {
        sListeners.delete(listener)
    }
}

function update(icon: string) {
    sIcon = icon as AppIcon
    for (const listener of sListeners) listener()
}

function useAppIcon() {
    useEffect(() => {
        callNativeMethod('valenced.appIcon.get', []).then(update, () => {
            update('unavailable')
        })
    }, [])
    return useSyncExternalStore(subscribe, () => sIcon)
}

export const ValencedAppIconSetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'toggle',
    IconComponent: () => <TableRowAssetIcon name="Discord" />,
    useTitle: () => 'Valenced app icon',
    useDescription: () =>
        'Discord’s icon on Valenced’s cyan. Your home screen may take a moment to show it',
    usePredicate: () => {
        const icon = useAppIcon()
        return icon !== null && icon !== 'unavailable'
    },
    useValue: () => useAppIcon() === 'valenced',
    onValueChange: on => {
        callNativeMethod('valenced.appIcon.set', [on ? 'valenced' : 'discord']).then(
            update,
        )
    },
}

declare module '@valenced/modules/native' {
    interface NativeMethods {
        'valenced.appIcon.get': [[], string]
        'valenced.appIcon.set': [[icon: string], string]
    }
}
