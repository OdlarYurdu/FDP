package az.odlaryurdu.fdp.table

/** Finds the cells that a name like Sheet1!$A$2:$A$9 means. */
internal class References(private val names: Map<String, String>, private val compute: Compute, private val sheet: (String?) -> Sheet?) {
    fun values(reference: String): List<Pair<Any?, String>>? {
        val out = ArrayList<Pair<Any?, String>>()
        for (part in split(reference.trim().removePrefix("=").removeSurrounding("(", ")"))) {
            val (on, name) = parts(part)
            val area = Names.area(name) ?: names[name.lowercase()]?.takeIf { it != reference }?.let { next -> values(next)?.let(out::addAll); null } ?: continue
            val s = sheet(on) ?: continue
            for (r in area.top..minOf(area.bottom, maxOf(area.top, s.rowCount))) {
                val row = s.row(r)
                if (row?.hidden == true) continue
                for (c in area.left..minOf(area.right, area.left + 5000)) {
                    val cell = row?.at(c)
                    out += (cell?.number ?: cell?.value?.let { v -> (if (cell.isOpen) compute.cell(s, r, c) else v).let { if (it is Failure) null else if (it is CharSequence) it.toString() else it } }) to (cell?.let { s.looks.getOrNull(it.look)?.format } ?: NumberFormats.GENERAL)
                    if (out.size >= MOST) return out
                }
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val MOST = 32_000

        /** The sheet and the rest of a name. A sheet between quotation marks has them doubled inside. */
        fun parts(reference: String): Pair<String?, String> {
            val at = reference.lastIndexOf('!')
            if (at < 0) return null to reference.trim()
            return reference.substring(0, at).trim().removeSurrounding("'").replace("''", "'").substringAfterLast(']') to reference.substring(at + 1).trim()
        }

        private fun split(list: String): List<String> {
            val out = ArrayList<String>()
            var from = 0
            var quoted = false
            for (i in list.indices) if (list[i] == '\'') quoted = !quoted else if (list[i] == ',' && !quoted) { out += list.substring(from, i); from = i + 1 }
            return out + list.substring(from)
        }
    }
}
