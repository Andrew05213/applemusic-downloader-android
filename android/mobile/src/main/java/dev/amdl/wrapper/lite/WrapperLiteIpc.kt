package dev.amdl.wrapper.lite

internal object WrapperLiteIpc {
    const val CMD_HELLO = 1
    const val CMD_LOGIN = 2
    const val CMD_ANSWER = 3
    const val CMD_CANCEL = 4
    const val CMD_START = 5
    const val CMD_STOP = 6
    const val CMD_WIPE = 7
    const val CMD_DOWNLOAD = 8
    const val CMD_CANCEL_DOWNLOAD = 9

    const val RSP_PROMPT = 101
    const val RSP_LOGIN_DONE = 102
    const val RSP_ANSWER = 103
    const val RSP_HELLO = 104
    const val RSP_START_DONE = 105
    const val RSP_STOP_DONE = 106
    const val RSP_WIPE_DONE = 107
    const val RSP_DOWNLOAD_DONE = 108
}
