package com.wutflow.app.pool.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class WpCommandServiceTest {
    @Test fun binderDeniesCallerWithoutPinnedHostIdentity() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        var endpoint:IBinder?=null
        val connected=CountDownLatch(1)
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName?,service:IBinder?){endpoint=service;connected.countDown()}
            override fun onServiceDisconnected(name:ComponentName?){}
        }
        assertTrue(context.bindService(Intent(context,WpCommandService::class.java),connection,Context.BIND_AUTO_CREATE))
        try{
            assertTrue(connected.await(10,TimeUnit.SECONDS))
            val data=Parcel.obtain(); val reply=Parcel.obtain()
            try{
                data.writeInterfaceToken(WpCommandService.DESCRIPTOR)
                data.writeString("{}");data.writeStrongBinder(null)
                assertTrue(endpoint!!.transact(WpCommandService.COMMAND,data,reply,0))
                reply.readException()
                assertEquals("NOT_AUTHORIZED",JSONObject(reply.readString()!!).getString("status"))
            }finally{data.recycle();reply.recycle()}
        }finally{context.unbindService(connection)}
    }
}
