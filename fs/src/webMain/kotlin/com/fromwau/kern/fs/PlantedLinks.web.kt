@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.toNodeBuffer

internal actual val systemLinkOwners: LinkOwners? =
    if (hostOs == HostOs.Windows || hostOs == HostOs.Other) null else LinkOwnersByPath(
        own = { path -> nodeCall(path) { nodeFs.lstatSync(path.toNodeBuffer(), bigintStats) }.toEntryOwner() },
        followed = { path -> nodeCall(path) { nodeFs.statSync(path.toNodeBuffer(), bigintStats) }.toEntryOwner() },
    )

private fun NodeStats.toEntryOwner(): EntryOwner =
    EntryOwner(fileType(), fileKey(), user = uid.toLongBits(), mode = permissionBits())
