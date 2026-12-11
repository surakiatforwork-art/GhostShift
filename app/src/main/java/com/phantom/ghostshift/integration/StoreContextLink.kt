package com.phantom.ghostshift.integration

import java.net.URI
import java.net.URLDecoder

/** CVS store-context v1. A link can only reserve an empty pair, never access files. */
object StoreContextLink {
    private val accounts=setOf("7-ELEVEN","CJ MORE","LOTUS'S GO FRESH","MINI BIG C","TOPS","TOPS DAILY","JIFFY","LAWSON")
    private val fieldsAllowed=setOf("v","account","branchCode","source","project","sheet","storeId","shopName","requestId")
    data class Request(val source:String,val requestId:String,val account:String,val branchCode:String,val shopName:String) {
        val key get()=source+":"+requestId
        val remark get()=listOf(account,branchCode,shopName).filter{it.isNotBlank()}.joinToString(" · ").take(120)
    }
    fun parse(raw:String):Request?=runCatching {
        require(raw.length<=4096)
        val uri=URI(raw)
        require(uri.scheme=="ghostshift"&&uri.rawAuthority=="branch"&&uri.rawPath.orEmpty().isEmpty()&&uri.rawFragment==null)
        val fields=linkedMapOf<String,String>()
        for(part in requireNotNull(uri.rawQuery).split('&')){
            val kv=part.split('=',limit=2)
            require(kv.size==2&&kv[0] in fieldsAllowed&&!fields.containsKey(kv[0]))
            val value=URLDecoder.decode(kv[1],"UTF-8")
            require(value.length<=512&&value.none{it.isISOControl()||it=='\uFFFD'})
            fields[kv[0]]=value
        }
        require(fields["v"]=="1")
        val source=requireNotNull(fields["source"])
        require(source in setOf("phantom-cvs","sme-cvs"))
        val requestId=requireNotNull(fields["requestId"])
        require(requestId.matches(Regex("[A-Za-z0-9_-]{8,80}")))
        val rawAccount=requireNotNull(fields["account"]).trim()
        val account=when{
            rawAccount.equals("CJ",true)||rawAccount.equals("CJ MORE",true)->"CJ MORE"
            rawAccount.equals("LOTUS GO FRESH",true)||rawAccount.equals("LOTUS'S GO FRESH",true)->"LOTUS'S GO FRESH"
            rawAccount.equals("BIGCMINI",true)||rawAccount.equals("MINI BIG C",true)->"MINI BIG C"
            rawAccount.equals("7-ELEVEN",true)->"7-ELEVEN"
            else->rawAccount
        }
        val rawCode=requireNotNull(fields["branchCode"]).trim()
        val code=if(account=="7-ELEVEN"&&rawCode.matches(Regex("[0-9]{1,5}")))rawCode.padStart(5,'0') else rawCode
        require(account in accounts&&code.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,31}"))&&code.any{it!='0'})
        if(account=="7-ELEVEN")require(code.matches(Regex("[0-9]{5}")))
        Request(source,requestId,account,code,fields["shopName"].orEmpty().trim())
    }.getOrNull()
}
