cmake_minimum_required(VERSION 3.22.1)
project(cameracastusb C)

add_library(cameracastusb SHARED
    libusb/core.c
    libusb/descriptor.c
    libusb/hotplug.c
    libusb/io.c
    libusb/sync.c
    libusb/strerror.c
    libusb/os/linux_usbfs.c
    libusb/os/events_posix.c
    libusb/os/threads_posix.c
    libusb/os/linux_netlink.c
    libuvc/src/ctrl.c
    libuvc/src/ctrl-gen.c
    libuvc/src/device.c
    libuvc/src/diag.c
    libuvc/src/frame.c
    libuvc/src/init.c
    libuvc/src/stream.c
    libuvc/src/misc.c
    usb_bridge.c
)

target_include_directories(cameracastusb PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/libusb-config
    ${CMAKE_CURRENT_SOURCE_DIR}/libusb
    ${CMAKE_CURRENT_SOURCE_DIR}/libuvc/include
)

target_compile_definitions(cameracastusb PRIVATE _GNU_SOURCE)
target_link_libraries(cameracastusb log)

target_compile_options(cameracastusb PRIVATE -Wall -Wno-unused-function -Wno-unused-parameter -Wno-sign-compare)
