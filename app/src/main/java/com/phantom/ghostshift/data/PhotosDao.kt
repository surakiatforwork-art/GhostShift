package com.phantom.ghostshift.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotosDao {
    @Query("SELECT * FROM photos ORDER BY idx ASC, kind ASC") // IN-1, OUT-1, IN-2... strict sort
    fun getAllSortedByIdx(): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos ORDER BY idx ASC, kind ASC")
    suspend fun getAllSortedByIdxOnce(): List<PhotoEntity>

    @Query("SELECT * FROM photos WHERE downloaded = 0 ORDER BY idx ASC, kind ASC")
    fun getPendingSorted(): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos WHERE downloaded = 1 ORDER BY downloadedAt ASC")
    fun getDownloadedSorted(): Flow<List<PhotoEntity>>

    @Upsert
    suspend fun upsert(photo: PhotoEntity): Long

    @Upsert
    suspend fun upsertPair(photos: List<PhotoEntity>)

    @androidx.room.Transaction
    suspend fun deleteAndResequence(deleted: List<PhotoEntity>, updated: List<PhotoEntity>) {
        deleted.forEach { delete(it) }
        if (updated.isNotEmpty()) upsertPair(updated)
    }

    @Delete
    suspend fun delete(photo: PhotoEntity)

    @Query("DELETE FROM photos")
    suspend fun deleteAll()
    
    @Query("SELECT * FROM photos WHERE id = :id")
    suspend fun getById(id: Long): PhotoEntity?

    @Query("SELECT * FROM store_context_receipts WHERE requestKey = :key")
    suspend fun storeReceipt(key:String):StoreContextReceipt?
    @androidx.room.Insert
    suspend fun insertStoreReceipt(receipt:StoreContextReceipt)
    /** Same transaction for both empty slots and receipt. Never modify prior pairs. */
    @androidx.room.Transaction
    suspend fun reserveStorePair(request:com.phantom.ghostshift.integration.StoreContextLink.Request):Long? {
        val receipt=storeReceipt(request.key)
        if(receipt!=null){
            require(receipt.account==request.account&&receipt.branchCode==request.branchCode){"Conflicting store request"}
            return null
        }
        val index=(getAllSortedByIdxOnce().maxOfOrNull{it.idx}?:0)+1
        val now=System.currentTimeMillis()
        var firstId=0L
        for(kind in com.phantom.ghostshift.domain.Kind.entries){
            val id=upsert(PhotoEntity(tag=kind.name+"-"+index,kind=kind,idx=index,createdAt=now,
                downloaded=false,downloadedAt=null,editedAt=null,filePath="",width=0,height=0,remark=request.remark))
            check(id>0)
            if(kind==com.phantom.ghostshift.domain.Kind.IN)firstId=id
        }
        check(firstId>0)
        insertStoreReceipt(StoreContextReceipt(request.key,request.account,request.branchCode,firstId))
        return firstId
    }
    @Query("UPDATE photos SET remark = :remark WHERE idx = :index")
    suspend fun updatePairRemark(index: Int, remark: String?)
}
