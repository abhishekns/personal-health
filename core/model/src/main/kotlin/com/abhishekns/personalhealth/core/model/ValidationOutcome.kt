package com.abhishekns.personalhealth.core.model

sealed interface ValidationOutcome<out T, out E> {
    data class Valid<T>(val value: T) : ValidationOutcome<T, Nothing>

    data class Invalid<E>(val errors: List<E>) : ValidationOutcome<Nothing, E> {
        init {
            require(errors.isNotEmpty()) { "Invalid outcomes require at least one error" }
        }
    }
}
