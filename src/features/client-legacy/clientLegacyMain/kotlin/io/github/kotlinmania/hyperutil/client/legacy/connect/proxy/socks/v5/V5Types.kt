package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5

public sealed class State {
    public data object SendingNegReq : State()
    public data object ReadingNegRes : State()
    public data object SendingAuthReq : State()
    public data object ReadingAuthRes : State()
    public data object SendingProxyReq : State()
    public data object ReadingProxyRes : State()

    private fun kmDiscriminant(): Int =
        when (this) {
            SendingNegReq -> 0
            ReadingNegRes -> 1
            SendingAuthReq -> 2
            ReadingAuthRes -> 3
            SendingProxyReq -> 4
            ReadingProxyRes -> 5
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}
