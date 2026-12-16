import {
    openReadyAlert,
    openUpdateAlert,
    restartToUpdate,
    updateDiscord,
} from './components'
import { checkForUpdate, refreshState, takeLaunchRequest } from './updater'

/**
 * When Discord opens: does what a notification button asked, asks to restart into an update
 * that's ready, or offers one, unless the popup is off, the version is skipped or an update runs.
 */
export async function checkOnLaunch() {
    const state = await refreshState()
    if (state.error || state.updating) return

    const requested = await takeLaunchRequest()
    if (requested === 'restart') return restartToUpdate()
    if (state.ready) return openReadyAlert(state)
    if (requested) {
        const check = await checkForUpdate()
        if (check.latest === requested) return updateDiscord(check)
    }

    if (!state.popup) return
    const check = await checkForUpdate()
    if (check.available && !check.skipped) openUpdateAlert(check, true)
}
