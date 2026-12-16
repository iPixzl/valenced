import TableRowAssetIcon from '@valenced/components/TableRowAssetIcon'
import { ToastActionCreators } from '@valenced/discord/actions'
import { lookupGeneratedIconComponent } from '@valenced/utils/discord'
import { useEffect } from 'react'
import { Setting } from '../constants'
import {
    openLogAlert,
    openOptionSheet,
    openReadyAlert,
    openUpdateAlert,
} from '../updates/components'
import {
    checkForUpdate,
    labelOf,
    openInstallPermission,
    readUpdaterLog,
    refreshState,
    setUpdaterSettings,
    useIsChecking,
    useUpdateCheck,
    useUpdaterState,
} from '../updates/updater'
import type { SettingsItem } from '@valenced/discord/modules/settings'

const CheckIcon = lookupGeneratedIconComponent('CheckmarkLargeIcon')

/** Loads the settings and checks for an update when the rows first show. */
function useLoad() {
    useEffect(() => {
        refreshState()
        checkForUpdate()
    }, [])
}

export const DiscordUpdateSetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'pressable',
    IconComponent: () => <TableRowAssetIcon name="DownloadIcon" />,
    useTitle: () => 'Discord version',
    useDescription: () => {
        useLoad()
        const state = useUpdaterState()
        const check = useUpdateCheck()
        const checking = useIsChecking()

        if (state?.updating) {
            const percent =
                state.fraction !== undefined
                    ? ` ${Math.round(state.fraction * 100)}%`
                    : ''
            return `Updating to ${state.updatingTo}: ${state.step}${percent}`
        }
        const failed = state?.failure
            ? `. Last update failed: ${state.failure}`
            : ''
        if (state?.ready)
            return `${state.readyName} is ready. Tap to restart Discord and finish updating${failed}`
        const installed = check?.installedName ?? state?.installedName ?? ''
        if (!check) return checking ? 'Checking for updates…' : installed
        if (check.error)
            return `${installed}. Couldn’t check for updates: ${check.error}`
        if (checking) return `${installed}. Checking for updates…`
        if (check.available)
            return `${check.latestName} is available${check.skipped ? ' (skipped)' : ''}. Tap to update${failed}`
        return `${installed}, up to date${failed}`
    },
    async onPress() {
        const state = await refreshState()
        if (state.ready) return openReadyAlert(state)
        const check = await checkForUpdate()
        if (check.available) return openUpdateAlert(check, false)

        ToastActionCreators.open('VALENCED_DISCORD_UPDATE', {
            text: check.error
                ? 'Couldn’t check for updates'
                : 'Discord is up to date',
            icon: CheckIcon,
        })
    },
}

export const UpdateChannelSetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'pressable',
    withArrow: true,
    IconComponent: () => <TableRowAssetIcon name="ChannelListIcon" />,
    useTitle: () => 'Update channel',
    usePredicate: () => !!useUpdaterState()?.channels,
    useDescription: () => {
        const state = useUpdaterState()
        const label = labelOf(
            state?.channels,
            state?.channelLabels,
            state?.channel,
        )
        return state?.channel === 'RECOMMENDED' && state.supportedName
            ? `${label} (${state.supportedName})`
            : (label ?? '')
    },
    onPress() {
        refreshState().then(state => {
            if (!state.channels) return
            openOptionSheet({
                title: 'Update channel',
                description: `Recommended is the Discord version Valenced was made for${state.supportedName ? ` (${state.supportedName})` : ''}. Stable, Beta and Alpha follow Discord’s newest, which Valenced may not support yet.`,
                values: state.channels,
                labels: state.channelLabels ?? state.channels,
                value: state.channel,
                onChange: channel => setUpdaterSettings({ channel }),
            })
        })
    },
}

export const UpdateCheckEverySetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'pressable',
    withArrow: true,
    IconComponent: () => <TableRowAssetIcon name="ClockIcon" />,
    useTitle: () => 'Check in the background',
    usePredicate: () => !!useUpdaterState()?.checkEveryValues,
    useDescription: () => {
        const state = useUpdaterState()
        const label = labelOf(
            state?.checkEveryValues,
            state?.checkEveryLabels,
            state?.checkEvery,
        )
        if (!label) return ''
        return state?.checkEvery === 'OFF'
            ? 'Never. Only when Discord opens'
            : `${label}, with a notification when there’s an update`
    },
    onPress() {
        refreshState().then(state => {
            if (!state.checkEveryValues) return
            openOptionSheet({
                title: 'Check in the background',
                description:
                    'How often to look for a Discord update while Discord is closed',
                values: state.checkEveryValues,
                labels: state.checkEveryLabels ?? state.checkEveryValues,
                value: state.checkEvery,
                onChange: checkEvery => setUpdaterSettings({ checkEvery }),
            })
        })
    },
}

export const UpdatePopupSetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'toggle',
    IconComponent: () => <TableRowAssetIcon name="BellIcon" />,
    useTitle: () => 'Update popup',
    useDescription: () => 'Ask when Discord opens and an update is out',
    usePredicate: () => useUpdaterState()?.popup !== undefined,
    useValue: () => useUpdaterState()?.popup ?? true,
    onValueChange: popup => {
        setUpdaterSettings({ popup })
    },
}

/** Shown only until Android lets Discord install its updates. */
export const UpdatePermissionSetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'pressable',
    withArrow: true,
    IconComponent: () => <TableRowAssetIcon name="ShieldIcon" />,
    useTitle: () => 'Allow installing updates',
    useDescription: () =>
        'Android has to let Discord install apps once, so it can update itself',
    usePredicate: () =>
        useUpdaterState()?.notReady === 'needs-install-permission',
    onPress() {
        openInstallPermission()
    },
}

/** What the updater did, to copy when something goes wrong. */
export const UpdateLogSetting: SettingsItem = {
    parent: Setting.Valenced,
    type: 'pressable',
    withArrow: true,
    IconComponent: () => <TableRowAssetIcon name="FileIcon" />,
    useTitle: () => 'Updater log',
    useDescription: () => 'What the updater did, to copy when an update fails',
    onPress() {
        readUpdaterLog().then(openLogAlert)
    },
}
