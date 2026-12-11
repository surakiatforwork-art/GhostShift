package com.phantom.ghostshift

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phantom.ghostshift.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreContextActivityTest {
    @Test fun coldAndWarmLinkCreateExactlyOnePairPerRequest(){
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        check(ctx.packageName.endsWith(".ecosystemqa"))
        val ui=inst.uiAutomation
        val db=AppDatabase.getDatabase(ctx)
        val dao=db.photosDao()
        val id="qa-"+java.util.UUID.randomUUID().toString()
        val id2=id+"-next"
        val marker="CVS fixture "+id.takeLast(12)
        val remark="7-ELEVEN · 99001 · "+marker
        val remark2="TOPS · 99001 · "+marker
        fun send(request:String,account:String="7-ELEVEN",source:String="sme-cvs",version:String="1"){
            val link=Intent(Intent.ACTION_VIEW,Uri.parse("ghostshift://branch?v="+version+"&source="+source+"&requestId="+request+"&account="+Uri.encode(account)+"&branchCode=99001&shopName="+Uri.encode(marker)))
                .setPackage(ctx.packageName).addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            assertNotNull(link.resolveActivity(ctx.packageManager))
            ctx.startActivity(link)
        }
        fun nodes():List<AccessibilityNodeInfo>{
            val root=ui.rootInActiveWindow?:return emptyList()
            if(root.packageName?.toString()!=ctx.packageName)return emptyList()
            val result=mutableListOf<AccessibilityNodeInfo>()
            fun walk(n:AccessibilityNodeInfo){result.add(n);for(i in 0 until n.childCount)n.getChild(i)?.let(::walk)}
            walk(root);return result
        }
        fun waitFor(label:String,condition:()->Boolean){
            val deadline=SystemClock.elapsedRealtime()+20000
            while(SystemClock.elapsedRealtime()<deadline){if(condition())return;SystemClock.sleep(150)}
            fail("Timed out: "+label+" visible="+nodes().mapNotNull{it.text?.toString()})
        }
        val before=runBlocking{dao.getAllSortedByIdxOnce()}
        fun assertRows(expected:Int){
            val after=runBlocking{dao.getAllSortedByIdxOnce()}
            assertEquals(before,after.filter{it.remark!=remark&&it.remark!=remark2})
            assertEquals(expected,after.count{it.remark==remark||it.remark==remark2})
            assertTrue(after.filter{it.remark==remark||it.remark==remark2}.all{it.filePath.isEmpty()&&!it.downloaded})
        }
        try{
            send(id)
            waitFor("first receipt"){runBlocking{dao.storeReceipt("sme-cvs:"+id)}!=null}
            waitFor("main dashboard"){nodes().any{it.contentDescription?.toString()=="Settings"}}
            assertRows(2)
            send(id)
            SystemClock.sleep(1200);assertRows(2)
            send(id+"-bad",version="2")
            SystemClock.sleep(800);assertRows(2)
            val settings=nodes().firstOrNull{it.contentDescription?.toString()=="Settings"}
            assertNotNull(settings)
            var target=settings
            while(target!=null&&!target.isClickable)target=target.parent
            assertTrue(target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true)
            waitFor("settings open"){nodes().isNotEmpty()&&nodes().none{it.contentDescription?.toString()=="Settings"}}
            send(id2,"TOPS","phantom-cvs")
            SystemClock.sleep(1500)
            assertNull("Settings must defer reservations",runBlocking{dao.storeReceipt("phantom-cvs:"+id2)})
            assertRows(2)
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            waitFor("deferred receipt"){runBlocking{dao.storeReceipt("phantom-cvs:"+id2)}!=null}
            assertRows(4)
            send(id2,"TOPS","phantom-cvs")
            SystemClock.sleep(1000);assertRows(4)
        }finally{
            runBlocking{
                for(r in listOf(remark,remark2))db.openHelper.writableDatabase.execSQL("DELETE FROM photos WHERE remark=? AND filePath='' AND downloaded=0",arrayOf(r))
                for(key in listOf("sme-cvs:"+id,"phantom-cvs:"+id2))db.openHelper.writableDatabase.execSQL("DELETE FROM store_context_receipts WHERE requestKey=?",arrayOf(key))
            }
        }
    }
}
