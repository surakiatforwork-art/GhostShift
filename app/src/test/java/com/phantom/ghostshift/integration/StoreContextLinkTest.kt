package com.phantom.ghostshift.integration
import org.junit.Test
import org.junit.Assert.*
class StoreContextLinkTest {
    private val base="ghostshift://branch?v=1&source=phantom-cvs&requestId=test-12345678&account=7-ELEVEN&branchCode=497&shopName=Test%20shop"
    @Test fun canonicalAndStrict(){
        val r=StoreContextLink.parse(base)!!
        assertEquals("00497",r.branchCode);assertEquals("7-ELEVEN · 00497 · Test shop",r.remark)
        assertNull(StoreContextLink.parse(base+"&branchCode=123"))
        assertNull(StoreContextLink.parse(base+"&action=delete"))
        assertNull(StoreContextLink.parse(base.replace("v=1","v=2")))
        assertNull(StoreContextLink.parse(base.replace("requestId=test-12345678&","")))
        assertNull(StoreContextLink.parse(base.replace("branchCode=497","branchCode=0")))
        assertNull(StoreContextLink.parse(base.replace("phantom-cvs","unknown")))
        assertNull(StoreContextLink.parse(base.replace("Test%20shop","%00")))
        assertEquals("CJ MORE",StoreContextLink.parse(base.replace("7-ELEVEN","CJ"))!!.account)
    }
}
