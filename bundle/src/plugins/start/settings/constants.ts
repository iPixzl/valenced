export const Setting = {
    // MAIN SETTINGS

    Valenced: 'Valenced',

    // SUBSETTINGS

    ValencedDiscord: 'ValencedDiscord',
    ValencedSourceRepository: 'ValencedSourceRepository',
    ValencedLicense: 'ValencedLicense',
    Reload: 'Reload',
    ValencedDeveloperMode: 'ValencedDeveloperMode',
    ValencedEnterRecoveryMode: 'ValencedEnterRecoveryMode',

    ValencedVersion: 'ValencedVersion',
    ReactVersion: 'ReactVersion',
    ReactNativeVersion: 'ReactNativeVersion',
    HermesVersion: 'HermesVersion',
    Compatibility: 'Compatibility',
    LoaderVersion: 'LoaderVersion',

    DiscordUpdate: 'ValencedDiscordUpdate',
    UpdateChannel: 'ValencedUpdateChannel',
    UpdateCheckEvery: 'ValencedUpdateCheckEvery',
    UpdatePopup: 'ValencedUpdatePopup',
    UpdatePermission: 'ValencedUpdatePermission',
    UpdateLog: 'ValencedUpdateLog',
    AppIcon: 'ValencedAppIcon',
} as const

export const RouteNames = {
    [Setting.Valenced]: 'Valenced',
} as const
