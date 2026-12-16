import {
    ActionSheetActionCreators,
    AlertActionCreators,
    ToastActionCreators,
} from '@valenced/discord/actions'
import { Design } from '@valenced/discord/design'
import { Clipboard } from '@valenced/externals/react-native-clipboard'
import { lookupGeneratedIconComponent } from '@valenced/utils/discord'
import {
    installUpdate,
    openInstallPermission,
    refreshState,
    setReadyHandler,
    setUpdaterSettings,
    startUpdate,
} from './updater'
import type { UpdateCheck, UpdaterState } from './updater'

const {
    ActionSheet,
    AlertActionButton,
    AlertModal,
    BottomSheetTitleHeader,
    TableRadioGroup,
    TableRadioRow,
    Text,
} = Design

const DownloadIcon = lookupGeneratedIconComponent('DownloadIcon')

/** Starts the update, or explains what's in the way. */
export async function updateDiscord(check: UpdateCheck) {
    if (!check.latest) return

    const problem = await startUpdate(check.latest)
    if (problem === 'needs-install-permission')
        return AlertActionCreators.openAlert(
            'valenced-discord-update-permission',
            <InstallPermissionAlert onRetry={() => updateDiscord(check)} />,
        )
    if (problem)
        return AlertActionCreators.openAlert(
            'valenced-discord-update-problem',
            <ProblemAlert text={problem} />,
        )

    // Already downloaded and patched: only the restart is left
    const state = await refreshState()
    if (state.ready === check.latest) return openReadyAlert(state)

    ToastActionCreators.open('VALENCED_DISCORD_UPDATE', {
        text: `Updating to ${check.latestName}. You’ll be asked to restart when it’s ready`,
        icon: DownloadIcon,
    })
}

/** Installs the ready update, or explains what's in the way. */
export async function restartToUpdate() {
    const problem = await installUpdate()
    if (problem === 'needs-install-permission')
        return AlertActionCreators.openAlert(
            'valenced-discord-update-permission',
            <InstallPermissionAlert onRetry={restartToUpdate} />,
        )
    if (problem)
        return AlertActionCreators.openAlert(
            'valenced-discord-update-problem',
            <ProblemAlert text={problem} />,
        )
}

/** Asks to restart Discord into the update that's ready. */
export function openReadyAlert(state: UpdaterState) {
    if (!state.ready) return
    AlertActionCreators.openAlert(
        'valenced-discord-update-ready',
        <ReadyAlert name={state.readyName ?? state.ready} />,
    )
}

setReadyHandler(openReadyAlert)

function ReadyAlert({ name }: { name: string }) {
    return (
        <AlertModal
            title="Discord update ready"
            content={
                <Text color="text-default">
                    Discord{' '}
                    <Text variant="body-md/semibold" color="text-default">
                        {name}
                    </Text>{' '}
                    with Valenced is ready. Restart Discord to finish updating.
                    It closes for a few seconds and opens again, and your
                    settings and plugins stay.
                </Text>
            }
            actions={
                <>
                    <AlertActionButton
                        text="Restart now"
                        variant="primary"
                        onPress={() => {
                            restartToUpdate()
                        }}
                    />
                    <AlertActionButton text="Not yet" variant="secondary" />
                </>
            }
        />
    )
}

function InstallPermissionAlert({ onRetry }: { onRetry: () => unknown }) {
    return (
        <AlertModal
            title="Allow Discord to install updates"
            content={
                <Text color="text-default">
                    Valenced installs Discord updates from inside Discord, so
                    Android needs to let Discord install apps. Turn on “Allow
                    from this source”, come back, and tap Try again.
                </Text>
            }
            actions={
                <>
                    <AlertActionButton
                        text="Open settings"
                        variant="primary"
                        onPress={() => {
                            openInstallPermission()
                        }}
                    />
                    <AlertActionButton
                        text="Try again"
                        variant="secondary"
                        onPress={() => onRetry()}
                    />
                    <AlertActionButton text="Cancel" variant="secondary" />
                </>
            }
        />
    )
}

function ProblemAlert({ text }: { text: string }) {
    return (
        <AlertModal
            title="Couldn’t update Discord"
            content={<Text color="text-default">{text}</Text>}
            actions={<AlertActionButton text="Close" variant="secondary" />}
        />
    )
}

/**
 * Asks whether to update to the version [check] found.
 *
 * @param fromLaunch Whether Discord just opened, which also offers to skip the version.
 */
export function openUpdateAlert(check: UpdateCheck, fromLaunch: boolean) {
    AlertActionCreators.openAlert(
        'valenced-discord-update',
        <UpdateAlert check={check} fromLaunch={fromLaunch} />,
    )
}

function UpdateAlert({
    check,
    fromLaunch,
}: {
    check: UpdateCheck
    fromLaunch: boolean
}) {
    return (
        <AlertModal
            title="Discord update available"
            content={
                <Text color="text-default">
                    Discord{' '}
                    <Text variant="body-md/semibold" color="text-default">
                        {check.latestName}
                    </Text>{' '}
                    is out (you have {check.installedName}). Valenced can
                    download it and add itself to it right here, while you keep
                    using Discord. You choose when to restart into it.
                </Text>
            }
            actions={
                <>
                    <AlertActionButton
                        text="Update"
                        variant="primary"
                        onPress={() => {
                            updateDiscord(check)
                        }}
                    />
                    <AlertActionButton text="Later" variant="secondary" />
                    {fromLaunch && (
                        <AlertActionButton
                            text="Skip this version"
                            variant="secondary"
                            onPress={() =>
                                setUpdaterSettings({ skipped: check.latest })
                            }
                        />
                    )}
                </>
            }
        />
    )
}

/** Shows the updater's log, to copy and send to whoever helps. */
export function openLogAlert(log: string) {
    AlertActionCreators.openAlert(
        'valenced-discord-update-log',
        <LogAlert log={log} />,
    )
}

function LogAlert({ log }: { log: string }) {
    const shown = log.length > 3000 ? `…${log.slice(-3000)}` : log
    return (
        <AlertModal
            title="Updater log"
            content={
                <Text variant="text-xs/normal" color="text-default">
                    {shown || 'Nothing yet'}
                </Text>
            }
            actions={
                <>
                    <AlertActionButton
                        text="Copy"
                        variant="primary"
                        onPress={() => {
                            Clipboard.setString(log)
                            ToastActionCreators.open('VALENCED_UPDATE_LOG', {
                                text: 'Copied the updater log',
                                icon: DownloadIcon,
                            })
                        }}
                    />
                    <AlertActionButton text="Close" variant="secondary" />
                </>
            }
        />
    )
}

export interface OptionSheetProps {
    title: string
    description?: string
    values: string[]
    labels: string[]
    value?: string
    onChange: (value: string) => void
}

function OptionSheet({
    title,
    description,
    values,
    labels,
    value,
    onChange,
}: OptionSheetProps) {
    return (
        <ActionSheet>
            <BottomSheetTitleHeader title={title} />
            <TableRadioGroup
                title={description}
                defaultValue={value}
                onChange={v => {
                    onChange(v as string)
                    ActionSheetActionCreators.hideActionSheet(
                        'VALENCED_UPDATE_OPTION',
                    )
                }}
            >
                {values.map((v, i) => (
                    <TableRadioRow key={v} label={labels[i] ?? v} value={v} />
                ))}
            </TableRadioGroup>
        </ActionSheet>
    )
}

export function openOptionSheet(props: OptionSheetProps) {
    ActionSheetActionCreators.openLazy(
        Promise.resolve({ default: OptionSheet }),
        'VALENCED_UPDATE_OPTION',
        props,
        'stack',
    )
}
