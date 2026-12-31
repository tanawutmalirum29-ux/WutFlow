package com.wutflow.app.block

import org.junit.Assert.*
import org.junit.Test

class WbCloudQueuePolicyTest {
    private val first="abcd1234-abcd-0000-0000-000000000001"
    private val other="abcd1234-abcd-0000-0000-000000000002"
    @Test fun bindingSurvivesDisconnectAndRejectsDifferentPrincipal(){
        assertTrue(WbCloudQueuePolicy.canBind(null,first))
        assertTrue(WbCloudQueuePolicy.canBind(first,first))
        assertFalse(WbCloudQueuePolicy.canBind(first,other))
        assertFalse(WbCloudQueuePolicy.canBind("broken",first))
        assertFalse(WbCloudQueuePolicy.canBind(null,"broken"))
    }
    @Test fun blockedItemDoesNotStarveOtherUnsentPayloads(){
        val a="a".repeat(64)+".json";val b="b".repeat(64)+".json"
        assertFalse(WbCloudQueuePolicy.canSend(a,false,true))
        assertTrue(WbCloudQueuePolicy.canSend(b,false,false))
        assertFalse(WbCloudQueuePolicy.canSend(b,true,false))
        assertFalse(WbCloudQueuePolicy.canSend("registry.json",false,false))
        assertTrue(WbCloudQueuePolicy.canSend(a,false,false)) // explicit retry removed marker
    }
}
