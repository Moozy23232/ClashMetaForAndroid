package com.github.kr328.clash.design.model

import com.github.kr328.clash.core.model.Provider

internal class ProviderState(val provider: Provider) {
    val canUpdate = provider.vehicleType != Provider.VehicleType.Inline
    var updatedAt = provider.updatedAt
    var updating = false
}
