"""Maintain the single TCP mapping used by the Android API."""

import argparse
import os
import socket
from urllib.error import HTTPError
from urllib.parse import urljoin, urlparse
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET


PORT = 18443
SERVICE = "urn:schemas-upnp-org:service:WANIPConnection:1"
DESCRIPTION = "shag-therapy-https"
SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
ET.register_namespace("s", SOAP)
ET.register_namespace("u", SERVICE)
opener = build_opener(ProxyHandler({}))


class RouterError(RuntimeError):
    def __init__(self, xml):
        self.code = xml.findtext(".//{*}errorCode")
        super().__init__(f"Router returned {self.code}: {xml.findtext('.//{*}errorDescription')}")


def request(control, action, arguments):
    envelope = ET.Element(ET.QName(SOAP, "Envelope"), {
        ET.QName(SOAP, "encodingStyle"): "http://schemas.xmlsoap.org/soap/encoding/"
    })
    body = ET.SubElement(envelope, ET.QName(SOAP, "Body"))
    method = ET.SubElement(body, ET.QName(SERVICE, action))
    for key, value in arguments.items():
        ET.SubElement(method, key).text = str(value)
    data = ET.tostring(envelope, encoding="utf-8", xml_declaration=True)
    packet = Request(control, data, {
        "Content-Type": 'text/xml; charset="utf-8"',
        "SOAPAction": f'"{SERVICE}#{action}"',
    })
    try:
        with opener.open(packet, timeout=5) as response:
            root = ET.fromstring(response.read())
    except HTTPError as error:
        if error.code != 500:
            raise
        raise RouterError(ET.fromstring(error.read())) from error
    return {node.tag.split("}")[-1]: node.text for node in root.iter() if not len(node)}


def maintain(remove=False):
    address = os.environ["SHAG_PUBLIC_IP"]
    lan = os.environ["SHAG_LAN_IP"]
    description_url = os.environ["SHAG_ROUTER_DESCRIPTION"]
    router = urlparse(description_url)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as route:
        route.connect((router.hostname, router.port or 80))
        if route.getsockname()[0] != lan:
            raise RuntimeError("The outgoing LAN address differs from SHAG_LAN_IP")
    with opener.open(description_url, timeout=5) as response:
        xml = ET.fromstring(response.read())
    service = next(node for node in xml.findall(".//{*}service") if node.findtext("{*}serviceType") == SERVICE)
    control = urljoin(description_url, service.findtext("{*}controlURL"))
    if urlparse(control).hostname != router.hostname:
        raise RuntimeError("Router advertised an unexpected control address")
    if request(control, "GetExternalIPAddress", {}).get("NewExternalIPAddress") != address:
        raise RuntimeError("Router WAN address differs from the certificate address")

    key = {"NewRemoteHost": "", "NewExternalPort": PORT, "NewProtocol": "TCP"}
    try:
        current = request(control, "GetSpecificPortMappingEntry", key)
    except RouterError as error:
        if error.code != "714":
            raise
        current = None
    if current and (current.get("NewInternalClient"), current.get("NewInternalPort"),
                    current.get("NewPortMappingDescription")) != (lan, str(PORT), DESCRIPTION):
        raise RuntimeError(f"TCP {PORT} is reserved by another mapping")
    if remove:
        if current:
            request(control, "DeletePortMapping", key)
        return
    request(control, "AddPortMapping", {
        **key, "NewInternalPort": PORT, "NewInternalClient": lan,
        "NewEnabled": 1, "NewPortMappingDescription": DESCRIPTION, "NewLeaseDuration": 3600,
    })
    current = request(control, "GetSpecificPortMappingEntry", key)
    if current.get("NewInternalClient") != lan or current.get("NewInternalPort") != str(PORT):
        raise RuntimeError("Router did not confirm the requested mapping")
    print(f"TCP {PORT} -> {lan}:{PORT}; router-reported lease {current.get('NewLeaseDuration')} seconds")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--remove", action="store_true")
    maintain(parser.parse_args().remove)
