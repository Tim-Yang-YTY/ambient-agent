package app.balltracker
import java.io.File
import org.json.JSONObject
import kotlin.system.measureNanoTime

fun main() {
    val maps = File("app/src/main/assets/maps").listFiles()!!.sortedBy { it.name }.map {
        val o=JSONObject(it.readText())
        val base=OriginalMap.parse(o)
        val opt=AppMap.parse(o)
        val ss=o.getJSONArray("screens")
        val labels=(0 until ss.length()).map { i ->
            val e=ss.getJSONObject(i).getJSONArray("elements")
            (0 until e.length()).map { j -> e.getJSONObject(j).getString("text") }.take(30)
        }
        Triple(base,opt,labels)
    }
    val start=measureNanoTime { maps.forEach { it.second.warmIndex() } }
    println("Index construction (all 9, cold) ${start/1000000} ms")
    var checked=0
    val a=mutableListOf<Long>(); val b=mutableListOf<Long>()
    fun run(record:Boolean) {
        for ((base,opt,screens) in maps) for ((idx,labels) in screens.withIndex()) {
            if (!record && idx>=3) break
            val q=labels.firstOrNull { Goal.norm(it).isNotEmpty() } ?: "未知"
            fun old():String {
                val g=base.findGoal(q)
                return listOf(base.identify(labels)?.id,g?.first?.id,g?.second?.text).toString()
            }
            fun new():String {
                val g=opt.findGoal(q)
                return listOf(opt.identify(labels)?.id,g?.first?.id,g?.second?.text).toString()
            }
            var x=""; var y=""
            fun one(){val t=measureNanoTime{x=old()}; if(record)a.add(t)}
            fun two(){val t=measureNanoTime{y=new()}; if(record)b.add(t)}
            if(idx%2==0){one();two()}else{two();one()}
            check(x==y){"${opt.pkg} $idx : $x != $y"}
            if(record)checked++
        }
    }
    run(false)
    run(true)
    println("identical results for $checked screens")
    for(data in listOf(a,b)) {
        data.sort()
        println("p50=${data[data.size/2]/1e6} ms p95=${data[(data.size*0.95).toInt()]/1e6} ms")
    }
}
