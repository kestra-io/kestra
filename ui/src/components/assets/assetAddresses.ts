import {metadataStrings} from "./assetTools"

// The DNS names and IPs the tool that owns the asset lists, replaced as a whole on each of its writes.
export const ADDRESSES_METADATA_KEY = "system.addresses"
// The DNS names consumers reach the asset by, written by the server only.
export const LEARNED_ADDRESSES_METADATA_KEY = "system.learnedAddresses"

export interface AssetAddressLists {
    owned: string[];
    learned: string[];
}

export function assetAddresses(metadata: Record<string, unknown> | undefined): AssetAddressLists {
    return {
        owned: metadataStrings(metadata, ADDRESSES_METADATA_KEY),
        learned: metadataStrings(metadata, LEARNED_ADDRESSES_METADATA_KEY),
    }
}
