package io.github.mahfaas.aegismcp

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class AegisMcpServerApplication

fun main(args: Array<String>) {
    runApplication<AegisMcpServerApplication>(*args)
}
