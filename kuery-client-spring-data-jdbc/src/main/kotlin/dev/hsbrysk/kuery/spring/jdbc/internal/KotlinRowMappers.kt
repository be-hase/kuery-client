@file:OptIn(KueryClientInternalApi::class)

package dev.hsbrysk.kuery.spring.jdbc.internal

import dev.hsbrysk.kuery.core.KueryClientInternalApi
import dev.hsbrysk.kuery.spring.data.internal.ValueClassColumnConverter
import dev.hsbrysk.kuery.spring.data.internal.callConstructor
import dev.hsbrysk.kuery.spring.data.internal.hasValueClassConstructorParameters
import org.springframework.beans.TypeConverter
import org.springframework.core.ResolvableType
import org.springframework.core.convert.ConversionService
import org.springframework.core.convert.TypeDescriptor
import org.springframework.jdbc.IncorrectResultSetColumnCountException
import org.springframework.jdbc.core.BeanPropertyRowMapper
import org.springframework.jdbc.core.DataClassRowMapper
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.SingleColumnRowMapper
import org.springframework.jdbc.support.JdbcUtils
import java.beans.PropertyDescriptor
import java.sql.Date
import java.sql.ResultSet
import java.sql.ResultSetMetaData
import java.sql.SQLException
import java.sql.Time
import java.time.Instant
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.jvm.javaType

/**
 * Maps a single-column row to a value class ("fetch type is the value class itself"). The column
 * value is retrieved as the (deepest) underlying type, converted, and boxed through the primary
 * constructor so `init` validation runs. A registered reading converter targeting the value
 * class takes precedence over automatic boxing. SQL NULL maps to a null row value.
 */
internal class ValueClassScalarRowMapper(
    kClass: KClass<*>,
    private val conversionService: ConversionService,
) : RowMapper<Any?> {
    private val converter = ValueClassColumnConverter(kClass, conversionService)

    override fun mapRow(
        rs: ResultSet,
        rowNum: Int,
    ): Any? {
        // Same contract as Spring's SingleColumnRowMapper: a scalar fetch requires exactly one column.
        val columnCount = rs.metaData.columnCount
        if (columnCount != 1) {
            throw IncorrectResultSetColumnCountException(1, columnCount)
        }
        val raw = JdbcUtils.getResultSetValue(rs, FIRST_COLUMN)
        return converter.convert(raw) { type -> retrieveTyped(rs, FIRST_COLUMN, type, raw, conversionService) }
    }

    companion object {
        private const val FIRST_COLUMN = 1
    }
}

// Re-reads the column as [type], returning [raw] if the driver cannot produce that type so the
// caller can fall back to the ConversionService.
private fun retrieveTyped(
    rs: ResultSet,
    index: Int,
    type: Class<*>,
    raw: Any?,
    conversionService: ConversionService,
): Any? = try {
    getColumnValuePreferringConversion(rs, index, type, conversionService) {
        JdbcUtils.getResultSetValue(rs, index, type)
    }
} catch (@Suppress("SwallowedException") ex: SQLException) {
    raw
}

/**
 * Reads a column without a type hint when the [ConversionService] can produce [type] from the raw
 * value, and through [retrieveTyped] otherwise.
 *
 * `JdbcUtils.getResultSetValue(rs, index, type)` calls `ResultSet.getObject(int, Class)` for types
 * it has no dedicated getter for. Drivers reject application classes and collections with an
 * SQLException, which `JdbcUtils` swallows before reading the raw value, so every such column of
 * every row would pay for an exception. The same goes for [Instant], which MySQL Connector/J and
 * the PostgreSQL driver reject. Other JDK types stay with the driver, whose native conversion can
 * differ from the ConversionService's, and enums stay with `JdbcUtils`, which reads them without a
 * typed `getObject`.
 */
private inline fun getColumnValuePreferringConversion(
    rs: ResultSet,
    index: Int,
    type: Class<*>,
    conversionService: ConversionService,
    retrieveTyped: () -> Any?,
): Any? {
    if (!OFTEN_REJECTED_BY_DRIVERS.get(type)) {
        return retrieveTyped()
    }
    val raw = JdbcUtils.getResultSetValue(rs, index)
    val usable = raw == null || type.isInstance(raw) || canConvert(raw, type, conversionService)
    return if (usable) raw else retrieveTyped()
}

// The ConversionService claims java.sql.Date and java.sql.Time to Instant because both extend
// java.util.Date, but their toInstant() always throws.
private fun canConvert(
    raw: Any,
    type: Class<*>,
    conversionService: ConversionService,
): Boolean = !(type == Instant::class.java && (raw is Date || raw is Time)) &&
    conversionService.canConvert(raw.javaClass, type)

// Cached per type because this is asked for every column of every row: evaluating it each time more
// than doubled the time to fetch a list of strings.
private val OFTEN_REJECTED_BY_DRIVERS = object : ClassValue<Boolean>() {
    override fun computeValue(type: Class<*>): Boolean = when {
        type.isEnum -> false
        type == Instant::class.java -> true
        type.packageName.startsWith("java.") ->
            Collection::class.java.isAssignableFrom(type) || Map::class.java.isAssignableFrom(type)
        else -> true
    }
}

/** A [SingleColumnRowMapper] that does not ask the driver for types only a converter can produce. */
internal class ConvertingSingleColumnRowMapper<T : Any>(
    requiredType: Class<T>,
    private val columnConversionService: ConversionService,
) : SingleColumnRowMapper<T>(requiredType, columnConversionService) {
    override fun getColumnValue(
        rs: ResultSet,
        index: Int,
        requiredType: Class<*>?,
    ): Any? = if (requiredType == null) {
        super.getColumnValue(rs, index)
    } else {
        getColumnValuePreferringConversion(rs, index, requiredType, columnConversionService) {
            super.getColumnValue(rs, index, requiredType)
        }
    }
}

/** A [DataClassRowMapper] that does not ask the driver for types only a converter can produce. */
internal class ConvertingDataClassRowMapper<T : Any>(
    mappedClass: Class<T>,
    private val columnConversionService: ConversionService,
) : DataClassRowMapper<T>(mappedClass) {
    init {
        conversionService = columnConversionService
    }

    override fun getColumnValue(
        rs: ResultSet,
        index: Int,
        pd: PropertyDescriptor,
    ): Any? = getColumnValue(rs, index, pd.propertyType)

    override fun getColumnValue(
        rs: ResultSet,
        index: Int,
        paramType: Class<*>,
    ): Any? = getColumnValuePreferringConversion(rs, index, paramType, columnConversionService) {
        super.getColumnValue(rs, index, paramType)
    }
}

/**
 * A [DataClassRowMapper] equivalent for Kotlin classes with value class constructor parameters,
 * which the Spring implementation cannot instantiate. The construction step is replaced:
 * constructor arguments are resolved by column matching (the lowercased parameter name, then its
 * underscored form) and the constructor is invoked through Kotlin reflection, which
 * handles value class boxing and, like `BeanUtils.instantiateClass`, applies Kotlin default values
 * by omitting null arguments for optional parameters. Column values are read with the same rule as
 * in [ConvertingDataClassRowMapper]. Everything else — non-value-class argument conversion and
 * setter population of non-constructor properties — is inherited from the Spring mapper.
 *
 * This extends [BeanPropertyRowMapper] rather than [DataClassRowMapper]: since Spring Framework
 * 7.1, `DataClassRowMapper.initialize` indexes the parameter names by the JVM constructor's
 * parameter count, which for a value class constructor includes a synthetic
 * `DefaultConstructorMarker` and so fails with an `ArrayIndexOutOfBoundsException`. The only
 * `DataClassRowMapper` behavior this mapper relied on — excluding constructor parameters from
 * setter population — is reproduced in [initialize].
 */
internal class ValueClassPropertyRowMapper(
    kClass: KClass<*>,
    private val kotlinConversionService: ConversionService,
) : BeanPropertyRowMapper<Any>(
    @Suppress("UNCHECKED_CAST")
    (kClass.java as Class<Any>),
) {
    private val constructor = requireNotNull(kClass.primaryConstructor) {
        "$kClass has no primary constructor"
    }.apply {
        // Parity with Spring's mappers, which make non-public constructors accessible.
        isAccessible = true
    }
    private val parameters = constructor.parameters.map { ConstructorParameter(it) }

    // The mapping of the last result set. Mappers are shared between queries and threads, so every
    // row checks that it still applies. A stale read only costs matching the labels again.
    @Volatile
    private var lastColumnMapping: ColumnMapping? = null

    init {
        conversionService = kotlinConversionService
    }

    // Called from the superclass constructor, so it must not touch this class's own properties.
    override fun initialize(mappedClass: Class<Any>) {
        super.initialize(mappedClass)
        // Like DataClassRowMapper: constructor parameters are bound through the constructor,
        // not through setters.
        mappedClass.kotlin.primaryConstructor?.parameters?.forEach { suppressProperty(it.name) }
    }

    override fun constructMappedInstance(
        rs: ResultSet,
        tc: TypeConverter,
    ): Any {
        val columnMapping = columnMapping(rs.metaData)
        val args = arrayOfNulls<Any?>(parameters.size)
        var useDefaults = false
        for (position in parameters.indices) {
            val parameter = parameters[position]
            val index = columnMapping.columnIndex(position)
                // No label matches: let the driver throw its own exception, which Spring translates.
                ?: rs.findColumn(parameter.underscoredName)
            // Value class columns are retrieved raw (no type hint) so a reading converter keyed on
            // the column's own type wins over the driver coercing the value to the underlying type;
            // the boxing path converts the raw value to the underlying via the ConversionService.
            // Non-value-class parameters keep Spring's TypeDescriptor-based conversion (full generics).
            val raw = if (parameter.isValueClass) {
                JdbcUtils.getResultSetValue(rs, index)
            } else {
                getColumnValue(rs, index, parameter.retrievalType)
            }
            val converted = parameter.convert(raw, tc) { type ->
                retrieveTyped(rs, index, type, raw, kotlinConversionService)
            }
            if (converted == null && parameter.isOptional) {
                useDefaults = true
            }
            args[position] = converted
        }
        // callBy is only needed to apply default values, and costs more than call.
        return callConstructor {
            if (useDefaults) constructor.callBy(argumentsWithoutDefaults(args)) else constructor.call(*args)
        }
    }

    // Omits null arguments for optional parameters so Kotlin default values apply, mirroring
    // BeanUtils.instantiateClass.
    private fun argumentsWithoutDefaults(args: Array<Any?>): Map<KParameter, Any?> = buildMap {
        parameters.forEachIndexed { position, parameter ->
            val value = args[position]
            if (value != null || !parameter.isOptional) {
                put(parameter.parameter, value)
            }
        }
    }

    override fun getColumnValue(
        rs: ResultSet,
        index: Int,
        pd: PropertyDescriptor,
    ): Any? = getColumnValue(rs, index, pd.propertyType)

    override fun getColumnValue(
        rs: ResultSet,
        index: Int,
        paramType: Class<*>,
    ): Any? = getColumnValuePreferringConversion(rs, index, paramType, kotlinConversionService) {
        super.getColumnValue(rs, index, paramType)
    }

    private fun columnMapping(metaData: ResultSetMetaData): ColumnMapping {
        lastColumnMapping?.takeIf { it.appliesTo(metaData) }?.let { return it }
        val labels = Array(metaData.columnCount) { JdbcUtils.lookupColumnName(metaData, it + 1) }
        val columnIndexes = IntArray(parameters.size) { findColumnIndex(labels, parameters[it]) }
        return ColumnMapping(labels, columnIndexes).also { lastColumnMapping = it }
    }

    // Matches the labels instead of probing with ResultSet.findColumn, which throws an SQLException
    // for every name that does not exist.
    private fun findColumnIndex(
        labels: Array<String>,
        parameter: ConstructorParameter,
    ): Int {
        for (name in listOf(parameter.lowerCasedName, parameter.underscoredName)) {
            val position = labels.indexOfFirst { it.equals(name, ignoreCase = true) }
            if (position >= 0) {
                return position + 1
            }
        }
        return ColumnMapping.NOT_FOUND
    }

    /** The column index of each constructor parameter, for result sets with these column [labels]. */
    private class ColumnMapping(
        private val labels: Array<String>,
        private val columnIndexes: IntArray,
    ) {
        fun appliesTo(metaData: ResultSetMetaData): Boolean = metaData.columnCount == labels.size &&
            labels.indices.all { labels[it] == JdbcUtils.lookupColumnName(metaData, it + 1) }

        /** The 1-based column index, or null when no label matches the parameter. */
        fun columnIndex(parameterPosition: Int): Int? = columnIndexes[parameterPosition].takeIf { it != NOT_FOUND }

        companion object {
            const val NOT_FOUND = -1
        }
    }

    private inner class ConstructorParameter(val parameter: KParameter) {
        private val name = checkNotNull(parameter.name)
        val lowerCasedName: String = lowerCaseName(name)
        val underscoredName: String = underscoreName(name)
        private val target = parameter.type.classifier as? KClass<*>
        private val valueClassConverter =
            if (target?.isValue == true) ValueClassColumnConverter(target, kotlinConversionService) else null
        val isValueClass = valueClassConverter != null
        val isOptional = parameter.isOptional

        // Retrieval hint for the non-value-class (Spring TypeDescriptor) path only; value class
        // columns are retrieved raw.
        val retrievalType: Class<*> = target?.javaObjectType ?: Any::class.java

        // Carries the full generic type (e.g. List<MyEnum>) so element-wise conversion works,
        // like Spring's MethodParameter-based TypeDescriptors.
        private val typeDescriptor: TypeDescriptor? = if (valueClassConverter != null) {
            null
        } else {
            runCatching { TypeDescriptor(ResolvableType.forType(parameter.type.javaType), null, null) }.getOrNull()
        }

        // Whether the property (the outer position) is declared nullable.
        private val outerNullable = parameter.type.isMarkedNullable

        fun convert(
            raw: Any?,
            tc: TypeConverter,
            retrieveTyped: (Class<*>) -> Any?,
        ): Any? = when {
            target == null -> raw
            // Outer-priority: a nullable property takes SQL NULL as the outer null, not into the
            // value class. This also decides the doubly-nullable case (nullable property + nullable
            // underlying), where SQL NULL is ambiguous, in favour of the outer null.
            valueClassConverter != null && raw == null && outerNullable -> null
            valueClassConverter != null -> valueClassConverter.convert(raw, retrieveTyped)
            else -> tc.convertIfNecessary(raw, target.javaObjectType, typeDescriptor)
        }
    }
}
