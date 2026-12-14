package com.plyg.droidserver.runner.container

/**
 * Docker imaj adı: `nginx`, `nginx:1.27`, `library/nginx`, `ghcr.io/owner/app:tag`, `alpine@sha256:…`.
 * Kayıt defteri adı yoksa Docker Hub (tek parçalı adlara `library/` eklenir).
 */
data class ImageRef(val registry: String, val repository: String, val tag: String?, val digest: String?) {
    /** Manifest isteğindeki referans: özet varsa o, yoksa etiket. */
    val reference: String get() = digest ?: tag ?: "latest"

    val baseUrl: String get() = (if (registry.startsWith("localhost") || registry.startsWith("127.")) "http://" else "https://") + registry

    override fun toString(): String = buildString {
        append(if (registry == DOCKER_HUB) repository.removePrefix("library/") else "$registry/$repository")
        tag?.let { append(':').append(it) }
        digest?.let { append('@').append(it) }
    }

    companion object {
        const val DOCKER_HUB = "registry-1.docker.io"
        private val COMPONENT = Regex("^[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*$")
        private val TAG = Regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$")
        private val DIGEST = Regex("^sha256:[a-f0-9]{64}$")

        fun parse(text: String): ImageRef {
            val s = text.trim()
            require(s.isNotEmpty() && s.length <= 255 && s.none { it.isWhitespace() }) { "geçersiz imaj adı: $text" }
            var rest = s
            var digest: String? = null
            rest.indexOf('@').takeIf { it >= 0 }?.let { at ->
                digest = rest.substring(at + 1)
                rest = rest.substring(0, at)
            }
            var tag: String? = null
            val slash = rest.lastIndexOf('/')
            rest.lastIndexOf(':').takeIf { it > slash }?.let { colon ->
                tag = rest.substring(colon + 1)
                rest = rest.substring(0, colon)
            }
            val parts = rest.split('/')
            val first = parts.first()
            val hasRegistry = parts.size > 1 && (first.contains('.') || first.contains(':') || first == "localhost")
            val registry = when {
                !hasRegistry -> DOCKER_HUB
                first == "docker.io" || first == "index.docker.io" -> DOCKER_HUB
                else -> first
            }
            var repo = (if (hasRegistry) parts.drop(1) else parts).joinToString("/")
            if (registry == DOCKER_HUB && '/' !in repo) repo = "library/$repo"
            require(repo.split('/').all { COMPONENT.matches(it) }) { "geçersiz imaj adı: $text" }
            tag?.let { require(TAG.matches(it)) { "geçersiz etiket: $it" } }
            digest?.let { require(DIGEST.matches(it)) { "geçersiz özet: $it" } }
            if (tag == null && digest == null) tag = "latest"
            return ImageRef(registry, repo, tag, digest)
        }
    }
}
