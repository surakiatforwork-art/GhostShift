package com.phantom.ghostshift
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phantom.ghostshift.data.*
import com.phantom.ghostshift.integration.StoreContextLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class StoreContextReservationTest {
    @Test fun reserveOnceAndNeverReplaceExistingPair()=runBlocking<Unit>{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val repo=PhotoRepository(ctx,db.photosDao())
            repo.reservePair("existing")
            val before=repo.currentPhotos()
            val request=StoreContextLink.parse("ghostshift://branch?v=1&source=sme-cvs&requestId=abcdefgh123&account=7-ELEVEN&branchCode=497&shopName=Test")!!
            val id=repo.reserveStorePair(request)
            assertNotNull(id)
            assertNull(repo.reserveStorePair(request))
            val after=repo.currentPhotos()
            assertEquals(4,after.size)
            assertEquals(before,after.filter{it.idx==1})
            assertTrue(after.filter{it.idx==2}.all{it.filePath.isEmpty()&&!it.downloaded&&it.remark==request.remark})
            assertTrue(runCatching{repo.reserveStorePair(request.copy(branchCode="00999"))}.isFailure)
            assertEquals(after,repo.currentPhotos())
            db.photosDao().deleteAll()
            assertNull(repo.reserveStorePair(request))
            assertTrue(repo.currentPhotos().isEmpty())
        }finally{db.close()}
    }
}
