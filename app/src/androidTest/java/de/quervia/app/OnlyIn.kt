package de.quervia.app

/**
 * For tests that set both font and orientation before measuring, or that depend on neither. CI selects one required
 * variant ("hoch" or "quer") before sharding. Place directly above @Test. Local runs still include every test.
 */
@Target(AnnotationTarget.FUNCTION)
annotation class OnlyIn(val variant: String)
