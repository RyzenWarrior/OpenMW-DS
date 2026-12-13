// Test stand-in for OpenMW's components/debug/debuglog.hpp: Log(Debug::X) << ... to stderr.
#pragma once
#include <iostream>
#include <sstream>
namespace Debug { enum Level { Error = 1, Warning = 2, Info = 3, Verbose = 4, Debug = 5 }; }
class Log
{
    std::ostringstream mStream;
public:
    explicit Log(Debug::Level) {}
    template <class T> Log& operator<<(const T& v) { mStream << v; return *this; }
    ~Log() { std::cerr << "[log] " << mStream.str() << std::endl; }
};
