package com.kingzcheung.xime.keyboard.prediction

/** 本地分支启发式，不代表真实词频或下一键的统计概率。 */
class NextKeyModel private constructor(
    private val root: Node,
    private val allowSyllableBoundaries: Boolean,
) {
    fun predict(prefix: String): Map<Char, Float> {
        if (prefix.isEmpty() || prefix.length > MAX_INPUT_LENGTH) return emptyMap()
        if (prefix.any { !it.isAsciiLetter() && !(allowSyllableBoundaries && it.isSeparator()) }) {
            return emptyMap()
        }
        val input = prefix.lowercase()
        if (!allowSyllableBoundaries) return predictWord(input)
        return predictSyllables(input)
    }

    private fun predictWord(prefix: String): Map<Char, Float> {
        var node = root
        for (letter in prefix) node = node.children[letter] ?: return emptyMap()
        return normalize(node.children.mapValues { it.value.wordCount.toDouble() })
    }

    private fun predictSyllables(prefix: String): Map<Char, Float> {
        // 合并同节点的切分路径，每步归一化；状态数不超过音节 Trie 节点数。
        var states: Map<Node, Double> = mapOf(root to 1.0)
        for (letter in prefix) {
            states = advance(states, letter)
            if (states.isEmpty()) return emptyMap()
        }
        val weights = linkedMapOf<Char, Double>()
        for ((node, mass) in states) {
            addBranches(weights, node, mass)
            if (node.terminal) addBranches(weights, root, mass * BOUNDARY_WEIGHT)
        }
        return normalize(weights)
    }

    private fun advance(states: Map<Node, Double>, letter: Char): Map<Node, Double> {
        val next = linkedMapOf<Node, Double>()
        for ((node, mass) in states) {
            if (letter.isSeparator()) {
                if (node.terminal) next.add(root, mass)
                continue
            }
            addTransition(next, node, letter, mass)
            if (node.terminal) addTransition(next, root, letter, mass * BOUNDARY_WEIGHT)
        }
        val total = next.values.sum()
        if (total == 0.0) return emptyMap()
        return next.mapValues { it.value / total }
    }

    private fun addTransition(next: MutableMap<Node, Double>, node: Node, letter: Char, mass: Double) {
        val child = node.children[letter] ?: return
        next.add(child, mass * child.wordCount / node.wordCount)
    }

    private fun addBranches(weights: MutableMap<Char, Double>, node: Node, mass: Double) {
        for ((letter, child) in node.children) {
            weights.add(letter, mass * child.wordCount / node.wordCount)
        }
    }

    private class Node {
        val children = linkedMapOf<Char, Node>()
        var terminal = false
        var wordCount = 0L
    }

    companion object {
        private const val MAX_INPUT_LENGTH = 128
        // 优先继续当前音节，但保留所有合法的多音节切分。
        private const val BOUNDARY_WEIGHT = 0.25

        fun fromWords(words: Sequence<String>): NextKeyModel = NextKeyModel(buildTrie(words), false)

        fun pinyin(): NextKeyModel = pinyinModel

        private val pinyinModel: NextKeyModel by lazy {
            NextKeyModel(buildTrie(PINYIN_SYLLABLES.splitToSequence(Regex("\\s+"))), true)
        }

        private fun buildTrie(words: Sequence<String>): Node {
            val root = Node()
            for (rawWord in words) {
                val word = rawWord.trim()
                if (word.isEmpty() || word.length > MAX_INPUT_LENGTH || word.any { !it.isAsciiLetter() }) continue
                var node = root
                val path = mutableListOf(root)
                for (letter in word.lowercase()) {
                    node = node.children.getOrPut(letter) { Node() }
                    path.add(node)
                }
                if (node.terminal) continue
                node.terminal = true
                // 每个不同词计一次；与 english.txt 的行号及排列无关。
                for (ancestor in path) ancestor.wordCount++
            }
            return root
        }

        private fun normalize(weights: Map<Char, Double>): Map<Char, Float> {
            val total = weights.values.sum()
            if (total <= 0.0 || !total.isFinite()) return emptyMap()
            return weights.mapValues { (_, weight) -> (weight / total).toFloat() }
        }

        private fun <T> MutableMap<T, Double>.add(key: T, weight: Double) {
            this[key] = (this[key] ?: 0.0) + weight
        }

        private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

        // 仅接受显式 ASCII 音节分隔符，不接受声调、数字或任意标点。
        private fun Char.isSeparator(): Boolean = this == '\'' || this == ' '

        // 自包含表逐项摘自 librime-t9/src/t9_pinyin_map.cc 的 T9PinyinMap::PinyinList。
        // 保留原表中的罕见音节以及以 v 表示的 ü；不依赖 JNI 或运行时文件 IO。
        private val PINYIN_SYLLABLES = """
            a ai an ang ao
            ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
            ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou
            chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo
            da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo
            e ei en eng er
            fa fan fang fei fen feng fiao fo fou fu
            ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
            ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
            ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
            ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
            la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lve lun luo lv
            ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
            na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nve nun nuo nv
            o ou
            pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
            qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
            ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo
            sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou
            shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo
            ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
            wa wai wan wang wei wen weng wo wu
            xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
            ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
            za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou
            zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
        """.trimIndent()
    }
}
