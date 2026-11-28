# Project Submission – BotJungle Buildathon 2026

## 1\. Team Details

- **Team name:** No Signal
- **Team leader:** Naveen Shaji George
- **Team members:** Abel George Thomas
- **College / Institution:** Graduates
- **Contact email or phone (team leader):** 8137917815

---

## 2\. Project Overview

- **Project title:** Overthinker – An AI-Powered Overthinking Robot

### Problem Statement

Most conventional robots are designed to perform specific tasks efficiently, following predefined instructions with little to no personality or conversational interaction.

Meanwhile, modern AI systems are becoming increasingly capable of understanding context, reasoning, and interacting naturally with humans. However, these capabilities are often disconnected from affordable physical robotic platforms.

Overthinker explores a humorous alternative: What if a robot could think, question its decisions, analyse situations, and sometimes overthink even the simplest tasks?

The project also explores how an AI-powered mobile robot can interact with its surroundings and provide conversational feedback about real-world situations, including environmental and everyday scenarios.

### Proposed Solution

Overthinker is an experimental AI-powered mobile robot that combines a physical ESP32-based robotic platform with an Android smartphone acting as its supervisory computer.

The smartphone acts as the robot's brain, handling AI interactions, contextual reasoning, personality, voice generation, and higher-level decision-making.

An ESP32 acts as the robot's Electronic Control Unit (ECU), responsible for low-level hardware interfacing and motor control.

A YDLIDAR X2 provides environmental perception by collecting distance measurements from the robot's surroundings.

The system integrates Google's Gemini AI to generate contextual responses, conversational interactions, and the robot's distinctive overthinking personality.

Rather than behaving like a conventional task-oriented robot, Overthinker communicates its thoughts, doubts, observations, and decisions in a humorous and interactive manner.

### Who Benefits From This Project?

- Students and robotics enthusiasts interested in AI and embedded systems.
- People interested in human-robot interaction.
- Educators demonstrating the integration of AI with physical robotics.
- Individuals exploring conversational AI and autonomous robotic systems.
- Environmental awareness and educational demonstrations through interactive robotics.

---

## 3\. Technical Details

### Hardware / Components Used

- ESP32 microcontroller.
- Android smartphone (supervisory computer).
- YDLIDAR X2 2D LiDAR sensor.
- CP2102 USB-to-UART interface.
- USB OTG connectivity.
- Mobile robotic chassis.
- DC motors and motor-driving electronics.
- Power supply system.

### Software / Programming Languages / Frameworks Used

**Android Application:**

- Kotlin.
- Jetpack Compose.
- Material Design 3.
- Android SDK.

**Artificial Intelligence:**

- Google Gemini 3.5 Flash-Lite API.
- Context-aware prompt engineering.
- Structured JSON responses.
- AI-driven conversational personality and decision-making.

**Embedded Systems:**

- ESP32 firmware.
- PlatformIO.
- Arduino framework.

**Communication and Integration:**

- USB OTG.
- Serial communication through CP2102.
- Wireless communication for supervisory robot control (integration in progress).

### Sensors, Boards, or Modules Used

| Component | Purpose |
| --- | --- |
| ESP32 | Low-level robotic control and hardware interfacing |
| YDLIDAR X2 | 2D environmental scanning and distance measurement |
| Android Smartphone | AI processing, supervisory control, and user interaction |
| CP2102 | USB-to-UART communication |
| DC Motors | Physical movement of the robot |
| Motor Driver | Motor control interface |

### Communication Protocols / Connectivity

- USB OTG for connecting external hardware to the Android smartphone.
- UART serial communication for LiDAR data acquisition.
- Wireless communication for smartphone-to-ESP32 supervisory control.
- API-based communication with Google's Gemini AI services.
- Structured JSON for exchanging AI-generated responses.

---

## 4\. Implementation

Overthinker follows a distributed architecture in which the Android smartphone acts as the high-level supervisory computer, while the ESP32 handles low-level robotic operations.

### System Architecture

**1. AI and Supervisory Layer – Android Smartphone**

The smartphone is mounted on the robotic platform and acts as the central processing and interaction unit.

It runs a custom Android application developed using Kotlin and Jetpack Compose.

Its responsibilities include:

- Managing user interactions.
- Communicating with the Gemini AI API.
- Maintaining conversational context.
- Generating the robot's personality and emotional responses.
- Processing structured AI responses.
- Providing voice output through native text-to-speech.
- Acting as the supervisory interface for robotic operations.

**2. Intelligence Layer – Google Gemini AI**

The Gemini API provides the conversational intelligence behind Overthinker.

The AI receives contextual information and generates structured responses based on the robot's personality.

The robot is designed to:

- Analyse situations.
- Question decisions.
- Express uncertainty.
- Generate humorous observations.
- Provide contextual responses.
- Maintain a consistent conversational personality.

**3. Perception Layer – YDLIDAR X2**

The YDLIDAR X2 provides 2D distance measurements of the surrounding environment.

It connects to the Android smartphone through a USB-to-UART interface and USB OTG.

The collected measurements are intended to provide environmental context to the supervisory intelligence layer.

**4. Embedded Control Layer – ESP32**

The ESP32 acts as the robot's ECU.

It is responsible for:

- Receiving movement commands.
- Controlling the motors through the motor driver.
- Executing low-level robotic operations.
- Handling hardware-level control independently of the AI application.

### Overall Working Principle

1. The Android application starts and initializes the robot's conversational interface.
2. The Gemini AI system generates responses using the predefined Overthinker personality.
3. The application converts AI-generated responses into spoken output.
4. The LiDAR system collects distance measurements from the surrounding environment.
5. Environmental information is intended to be integrated into the AI's contextual reasoning.
6. High-level movement commands are intended to be communicated to the ESP32.
7. The ESP32 executes the corresponding low-level motor-control operations.

The architecture separates high-level intelligence from low-level embedded control, allowing the AI application and robotic hardware to operate as independent subsystems.

**Current implementation status:**

The Android application, Gemini API integration, structured JSON responses, conversational personality, emotional responses, and native text-to-speech functionality have been implemented.

The LiDAR hardware is available, but real-time LiDAR integration with the application dashboard and contextual AI processing requires further integration and validation.

Physical movement control and complete Android–ESP32 integration are also ongoing development tasks.

---

## 5\. Setup and Usage

### Requirements

**Hardware:**

- ESP32 development board.
- Android smartphone.
- YDLIDAR X2.
- CP2102 USB-to-UART interface.
- USB OTG adapter.
- Robotic chassis.
- DC motors and motor driver.
- Appropriate power supply.

**Software:**

- Android Studio.
- Kotlin development environment.
- PlatformIO.
- Arduino framework for ESP32.
- Gemini API access.

### Setup Instructions

**Step 1 – Android Application**

1. Install Android Studio.
2. Clone the project source code.
3. Open the Android project.
4. Configure the required Gemini API credentials.
5. Build and install the application on an Android smartphone.

**Step 2 – ESP32 Firmware**

1. Open the ESP32 firmware project using PlatformIO.
2. Configure the board and required libraries.
3. Connect the ESP32 to the computer.
4. Compile and upload the firmware.
5. Connect the motor driver and robotic hardware according to the circuit documentation.

**Step 3 – LiDAR Setup**

1. Connect the YDLIDAR X2 to the CP2102 USB-to-UART interface.
2. Connect the interface to the Android smartphone using USB OTG.
3. Configure the serial communication parameters.
4. Verify LiDAR data acquisition.

**Step 4 – System Operation**

1. Power the robotic platform.
2. Launch the Overthinker Android application.
3. Initialize the AI interaction system.
4. Establish the required hardware communication.
5. Test conversational interaction and available robotic functions.

Note: Complete physical robot operation, real-time LiDAR integration, and hardware-software synchronization are still under development.

---

## 6\. Demo

- **Demo video link:** To be added.
- **Project source code:** Available in this repository.
- **Photos / Screenshots:** To be added to the `media/` folder.
- **Circuit diagrams:** To be added to the `hardware/` folder.
- **System architecture diagram:** To be added to the `hardware/` folder.

---

## 7\. Challenges and Future Improvements

### Challenges Faced

1. Integrating a resource-constrained ESP32 with a smartphone-based supervisory architecture.
2. Designing an AI personality that maintains consistent conversational behaviour.
3. Handling structured AI responses and converting them into usable application data.
4. Integrating external hardware such as LiDAR with an Android smartphone.
5. Managing communication between independent software and hardware subsystems.
6. Balancing AI processing, hardware responsiveness, and real-time robotic operations.

### How We Addressed Them

- Adopted a distributed architecture separating high-level intelligence from low-level embedded control.
- Used Jetpack Compose to develop the Android application.
- Integrated Gemini AI for conversational intelligence.
- Implemented structured JSON responses to simplify AI-to-application communication.
- Used USB OTG and serial communication for external sensor connectivity.
- Used ESP32 as a dedicated embedded controller rather than placing all processing responsibilities on the microcontroller.

### Future Improvements

- Complete real-time LiDAR integration.
- Implement reliable Android-to-ESP32 communication.
- Implement autonomous obstacle detection and avoidance.
- Integrate environmental observations into AI decision-making.
- Introduce context-aware navigation.
- Improve real-time sensor processing.
- Develop more advanced AI personality and emotional behaviour.
- Extend the platform to demonstrate applications in food, agriculture, and environmental awareness.

---

## 8\. Credits and References

- Google Gemini API – AI integration and conversational intelligence.
- Android Developers – Kotlin and Jetpack Compose documentation.
- Espressif Systems – ESP32 documentation.
- PlatformIO – Embedded development environment.
- YDLIDAR – LiDAR hardware and technical documentation.
- Open-source libraries and dependencies used in the project.

All third-party libraries, tools, and resources will be appropriately acknowledged in the source code and project documentation.

---

## 9\. Declaration

We hereby declare that the project submitted under the team name **No Signal** is our team's work.

We confirm that all third-party libraries, tools, resources, and external references used in the project are appropriately credited.

We understand that all submitted materials must comply with the Buildathon submission requirements.

- **Team leader name:** Naveen Shaji George
- **Date:** 28 November 2026
