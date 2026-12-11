package com.phantom.ghostshift.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Receipt survives card deletion/resequencing and retries. No photo contents stored. */
@Entity(tableName="store_context_receipts")
data class StoreContextReceipt(@PrimaryKey val requestKey:String,val account:String,val branchCode:String,val photoId:Long)
