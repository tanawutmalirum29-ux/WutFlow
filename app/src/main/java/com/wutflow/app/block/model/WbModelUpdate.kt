package com.wutflow.app.block.model

import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/** Download inert, bounded model data only. Origin is configured locally;
 * server-provided URLs, redirects, keys and code are never followed.
 * Call on a background thread. No credential is persisted or logged here.
 */
internal class WbHttpsModelSource(origin:String,private val bearer:()->String?){
    private val base=URI(origin).also{
        require(it.scheme=="https" && !it.host.isNullOrBlank() && it.userInfo==null &&
            it.rawQuery==null && it.rawFragment==null && it.path in listOf("","/"))
    }
    private fun get(path:String,max:Int):ByteArray{
        require((path.startsWith("/v1/wb/models/") || path.startsWith("/v1/wb/datasets/")) && !path.contains(".."))
        val token=bearer()?.takeIf{it.length in 20..512 && it.matches(Regex("[A-Za-z0-9._~-]+"))}
            ?:error("WB sync is not authorized")
        val uri=URI(base.scheme,null,base.host,base.port,path,null,null)
        val conn=uri.toURL().openConnection() as HttpsURLConnection
        try{
            conn.instanceFollowRedirects=false;conn.connectTimeout=7000;conn.readTimeout=10_000
            conn.requestMethod="GET";conn.setRequestProperty("Authorization","Bearer $token")
            conn.setRequestProperty("Accept","application/octet-stream")
            conn.setRequestProperty("Accept-Encoding","identity")
            require(conn.responseCode==200){"WB model endpoint did not return 200"}
            require(conn.contentLengthLong in -1L..max.toLong())
            val out=ByteArrayOutputStream()
            conn.inputStream.use{input->
                val buf=ByteArray(2048)
                while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=max);out.write(buf,0,n)}
            }
            return out.toByteArray().also{require(it.isNotEmpty())}
        }finally{conn.disconnect()}
    }
    /** Version is a simple checked pointer only, not a URL and not authority.
     * The independently verified manifest must match it before installation.
     */
    fun fetchCorpus(profile:String):WbCorpusPackage{
        require(WbModelFormat.identifier.matches(profile) && profile!="." && profile!="..")
        val route="/v1/wb/datasets/$profile"
        val digest=get("$route/latest",64).toString(Charsets.UTF_8)
        require(WbModelFormat.hashPattern.matches(digest))
        val p=WbCorpusPackage(get("$route/$digest/manifest.json",262_144),get("$route/$digest/manifest.sig",1024))
        require(WbModelFormat.digest(WbModelFormat.objectOf(p.manifest),"dataset_sha256")==digest)
        return p
    }
    fun fetch(profile:String):WbModelPackage{
        require(WbModelFormat.identifier.matches(profile) && profile!="." && profile!="..")
        val route="/v1/wb/models/$profile"
        val latest=get("$route/latest",64).toString(Charsets.UTF_8)
        require(latest.matches(Regex("[1-9][0-9]{0,9}")))
        val version=latest.toInt()
        val prefix="$route/$version"
        return WbModelPackage(get("$prefix/manifest.json",WbModelFormat.MAX_MANIFEST),
            get("$prefix/manifest.sig",WbModelFormat.MAX_SIGNATURE),get("$prefix/weights.json",WbModelFormat.MAX_WEIGHTS))
            .also{require(WbModelFormat.integer(WbModelFormat.objectOf(it.manifest),"model_version")==version)}
    }
}
