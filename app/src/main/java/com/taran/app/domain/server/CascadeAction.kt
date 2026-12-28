package com.taran.app.domain.server

import com.taran.app.data.control.ControlResponse
import com.taran.app.data.server.Cascade
import kotlinx.serialization.json.jsonPrimitive

enum class CascadeAction(val verb: String) {
    APPLY("apply"), CHECK("check"), REMOVE("remove");

    fun arguments(route: Cascade): List<String> {
        require(route.valid())
        return listOf(verb, route.id, route.port.toString(),
            route.target.substringBefore(':'), route.target.substringAfter(':'))
    }

    fun confirmed(response: ControlResponse, route: Cascade): Boolean =
        response.isOk && response.data["id"]?.jsonPrimitive?.content == route.id &&
            response.data["action"]?.jsonPrimitive?.content == verb
}
